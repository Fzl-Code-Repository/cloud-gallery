package com.fzl.gallery.error;

/** 400：请求本身不合法（比如文件不是图片、tag 为空串）。 */
public class BadRequestException extends GalleryException {
    public BadRequestException(String message) {
        super(400, message);
    }
}