package com.fzl.gallery.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * 用户中心的自有用户表。
 *
 * <p>不引 Spring Security 的 UserDetails：本项目鉴权只有「登录发 token / 拦截器验 token」
 * 两条路径，套一层 UserDetailsService 除了多写一个适配器没有任何收益。</p>
 *
 * <p>passwordHash 用 BCrypt（自带盐、可调 cost），永远不存明文，也永远不出现在任何 DTO 里。</p>
 */
@Entity
@Table(name = "gallery_user", indexes = {
        @Index(name = "idx_user_username", columnList = "username", unique = true),
        @Index(name = "idx_user_email", columnList = "email", unique = true)
})
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50, unique = true)
    private String username;

    @Column(nullable = false, length = 190, unique = true)
    private String email;

    /** BCrypt 串固定 60 字符，留到 100 给以后换算法（argon2 更长）留余量。 */
    @Column(nullable = false, length = 100)
    private String passwordHash;

    @Column(nullable = false, length = 80)
    private String displayName;

    /** USER / ADMIN。用 String 而不是 enum：加角色时不用改表结构，代价是代码里要校验。 */
    @Column(nullable = false, length = 20)
    private String role = "USER";

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected User() {
        // JPA 要求无参构造
    }

    public User(String username, String email, String passwordHash, String displayName) {
        this.username = username;
        this.email = email;
        this.passwordHash = passwordHash;
        this.displayName = displayName;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}