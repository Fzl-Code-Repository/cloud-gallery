package com.fzl.gallery.error;

/** 413：文件超过 10MB 业务上限。 */
public class PayloadTooLargeException extends GalleryException {
    public PayloadTooLargeException(String message) {
        super(413, message);
    }
}