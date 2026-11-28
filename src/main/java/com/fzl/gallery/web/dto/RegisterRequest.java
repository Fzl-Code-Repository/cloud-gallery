package com.fzl.gallery.web.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 注册请求。校验放在 DTO 上，controller 里就不用写一堆 if。 */
public record RegisterRequest(
        @NotBlank(message = "用户名不能为空")
        @Size(min = 3, max = 50, message = "用户名长度需在 3-50 之间")
        /*
         * 拦住 @：登录支持「用户名或邮箱」，若用户名本身长得像邮箱，
         * findByUsernameOrEmail(u, u) 就可能命中两个不同用户，语义会变模糊。
         */
        @Pattern(regexp = "^[A-Za-z0-9_.-]+$", message = "用户名只能包含字母、数字、下划线、点和短横线")
        String username,

        @NotBlank(message = "邮箱不能为空")
        @Email(message = "邮箱格式不正确")
        @Size(max = 190, message = "邮箱过长")
        String email,

        @NotBlank(message = "密码不能为空")
        @Size(min = 8, max = 72, message = "密码长度需在 8-72 之间")
        /*
         * 上限 72 是 BCrypt 的硬限制：超过 72 字节的部分会被静默丢弃，
         * 意味着 "password1234567890...A" 和 "...B" 可能算出同一个 hash。
         * 与其静默截断，不如在校验层直接拒绝超长密码。
         */
        String password,

        @Size(max = 80, message = "昵称最长 80 字符")
        String displayName
) {
}