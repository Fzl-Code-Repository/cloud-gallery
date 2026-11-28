package com.fzl.gallery.service;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fzl.gallery.config.GalleryProperties;
import com.fzl.gallery.domain.User;
import com.fzl.gallery.error.ConflictException;
import com.fzl.gallery.error.UnauthorizedException;
import com.fzl.gallery.repo.UserRepository;
import com.fzl.gallery.security.JwtService;
import com.fzl.gallery.web.dto.AuthResponse;
import com.fzl.gallery.web.dto.LoginRequest;
import com.fzl.gallery.web.dto.RegisterRequest;
import com.fzl.gallery.web.dto.UserResponse;

/**
 * 用户中心：注册 / 登录。
 *
 * <p>BCrypt 的 cost 用默认 10（约 60-80ms 一次）。调到 12 会让单次登录变成 ~250ms，
 * 在低配机器上体感明显；10 已经是"暴力破解成本足够高"的行业默认值。</p>
 */
@Service
public class UserService {

    private final UserRepository userRepository;
    private final JwtService jwtService;
    private final GalleryProperties properties;
    private final BCryptPasswordEncoder passwordEncoder;

    public UserService(UserRepository userRepository, JwtService jwtService, GalleryProperties properties) {
        this.userRepository = userRepository;
        this.jwtService = jwtService;
        this.properties = properties;
        this.passwordEncoder = new BCryptPasswordEncoder();
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String username = request.username().trim();
        String email = request.email().trim().toLowerCase();

        // 先查再插会有并发窗口（两个请求同时通过检查），但唯一索引是最终防线：
        // 真撞上了会抛 DataIntegrityViolation，这里在 catch 里翻成 409。
        if (userRepository.existsByUsername(username)) {
            throw new ConflictException("用户名已被占用");
        }
        if (userRepository.existsByEmail(email)) {
            throw new ConflictException("邮箱已被注册");
        }

        String displayName = (request.displayName() == null || request.displayName().isBlank())
                ? username
                : request.displayName().trim();

        User user = new User(username, email, passwordEncoder.encode(request.password()), displayName);
        try {
            user = userRepository.saveAndFlush(user);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new ConflictException("用户名或邮箱已被占用");
        }

        return buildAuthResponse(user);
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest request) {
        String identifier = request.identifier().trim();
        User user = userRepository.findByUsernameOrEmail(identifier, identifier.toLowerCase())
                // 用户名/邮箱不存在 与 密码错误 返回**同一条消息**：
                // 分开报会让攻击者能枚举出哪些账号真实存在。
                .orElseThrow(() -> new UnauthorizedException("用户名或密码错误"));

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new UnauthorizedException("用户名或密码错误");
        }
        return buildAuthResponse(user);
    }

    private AuthResponse buildAuthResponse(User user) {
        String token = jwtService.issue(user.getId(), user.getUsername(), user.getDisplayName(), user.getRole());
        return new AuthResponse(
                token,
                "Bearer",
                properties.getJwt().getTtl().toSeconds(),
                new UserResponse(user.getId(), user.getUsername(), user.getEmail(),
                        user.getDisplayName(), user.getRole(), user.getCreatedAt()));
    }
}