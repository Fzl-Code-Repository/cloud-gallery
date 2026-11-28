package com.fzl.gallery.error;

/** 404：资源不存在。注意被删掉的图片也走这里，而不是 403，避免泄露「存在但无权」。 */
public class NotFoundException extends GalleryException {
    public NotFoundException(String message) {
        super(404, message);
    }
}