package com.fzl.gallery.web;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fzl.gallery.service.UserService;
import com.fzl.gallery.web.dto.AuthResponse;
import com.fzl.gallery.web.dto.LoginRequest;
import com.fzl.gallery.web.dto.RegisterRequest;

import jakarta.validation.Valid;

/**
 * 认证接口。这两个路径在拦截器里是排除的（见 WebConfig），不需要 token。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserService userService;

    public AuthController(UserService userService) {
        this.userService = userService;
    }

    /**
     * 注册。直接把 token 一起返回，省掉「注册成功后自动跳登录页再填一次密码」的体验断裂。
     */
    @PostMapping("/register")
    public AuthResponse register(@Valid @RequestBody RegisterRequest request) {
        return userService.register(request);
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return userService.login(request);
    }
}