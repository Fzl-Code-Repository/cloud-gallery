package com.fzl.gallery.error;

/**
 * 500：存储层真的坏了（磁盘满、权限不足）。
 *
 * <p>单独一个类型是为了让 advice 能区分「用户输入错」和「我们这边错」，
 * 后者日志要带堆栈，前者不需要。</p>
 */
public class StorageException extends GalleryException {
    public StorageException(String message, Throwable cause) {
        super(500, message, cause);
    }
}