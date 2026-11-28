package com.fzl.gallery.error;

/**
 * 业务异常基类。
 *
 * <p>单独放在 error 包而不是 web 包：storage / service 层也要抛「找不到」「无权限」，
 * 这些层不应该依赖 web 层。web 层的 {@code ApiExceptionHandler} 只负责把 status 翻成 HTTP 码。</p>
 */
public class GalleryException extends RuntimeException {

    private final int status;

    protected GalleryException(int status, String message) {
        super(message);
        this.status = status;
    }

    protected GalleryException(int status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public int getStatus() {
        return status;
    }
}