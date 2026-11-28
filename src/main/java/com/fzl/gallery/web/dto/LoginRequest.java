package com.fzl.gallery.web.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 登录请求。identifier 允许填用户名或邮箱——很多人记不住自己注册时用的哪个，
 * 强制二选一会造成大量"我明明密码没错"的客服工单。
 */
public record LoginRequest(
        @NotBlank(message = "用户名或邮箱不能为空") String identifier,
        @NotBlank(message = "密码不能为空") String password
) {
}