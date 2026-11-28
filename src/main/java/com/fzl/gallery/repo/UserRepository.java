package com.fzl.gallery.repo;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.fzl.gallery.domain.User;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByUsername(String username);

    /**
     * 登录允许用用户名或邮箱，用一条查询搞定，省一次往返。
     * 注意：调用方拿到的 username 可能真的是邮箱，所以注册时要拦住「username 里含 @」。
     */
    Optional<User> findByUsernameOrEmail(String username, String email);

    boolean existsByUsername(String username);

    boolean existsByEmail(String email);
}