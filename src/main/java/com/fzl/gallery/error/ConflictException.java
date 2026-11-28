package com.fzl.gallery.error;

/** 409：唯一约束冲突（用户名/邮箱已被占用）。 */
public class ConflictException extends GalleryException {
    public ConflictException(String message) {
        super(409, message);
    }
}