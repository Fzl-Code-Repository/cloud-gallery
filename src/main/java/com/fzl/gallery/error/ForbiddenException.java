package com.fzl.gallery.error;

/** 403：登录了，但这不是你的资源。 */
public class ForbiddenException extends GalleryException {
    public ForbiddenException(String message) {
        super(403, message);
    }
}