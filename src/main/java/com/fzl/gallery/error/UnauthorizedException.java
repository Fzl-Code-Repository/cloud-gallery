package com.fzl.gallery.error;

/** 401：没带 token / token 过期或伪造 / 账号密码不对。 */
public class UnauthorizedException extends GalleryException {
    public UnauthorizedException(String message) {
        super(401, message);
    }
}