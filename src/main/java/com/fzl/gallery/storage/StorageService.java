package com.fzl.gallery.storage;

/**
 * 存储抽象。
 *
 * <p><b>换 S3 / OSS 只改实现，不动业务代码。</b> 约定的语义：</p>
 * <ul>
 *   <li>key 是**相对**键，形如 {@code 202611/ab12cd34..._thumb.jpg}，永远不传绝对路径；
 *       带不带前导斜杠由实现自己归一化。</li>
 *   <li>key 里不允许出现 {@code ..}、反斜杠、盘符——实现必须拒绝而不是「尽力解析」，
 *       否则一个上传接口就能把整个磁盘读出去。</li>
 *   <li>写入是「全有或全无」：失败不能留半截文件，否则重试时会同名冲突。</li>
 *   <li>读取找不到时返回空 Optional 而不是抛异常——调用方要能把它翻成 404。</li>
 * </ul>
 *
 * <p>之所以是同步阻塞式接口而不是 Reactor/Mono：本项目全部 I/O 都在请求线程里完成，
 * 图片最大 10MB，本地磁盘写一次是毫秒级；引入响应式只会让 multipart 处理变复杂。
 * 真要换 S3，在实现里用同步 SDK 即可，Spring MVC 线程模型完全撑得住。</p>
 */
public interface StorageService {

    /** 写入（覆盖）一个对象。父目录由实现自行创建。 */
    void write(String key, byte[] content);

    /** 读取。不存在返回 {@code Optional.empty()}。 */
    java.util.Optional<byte[]> read(String key);

    /** 删除。不存在视为成功（幂等），返回是否真的删掉了。 */
    boolean delete(String key);

    boolean exists(String key);

    /** 对象字节数；不存在返回 0。 */
    long size(String key);

    /** 供健康接口汇报「存储根目录」。LocalDisk 返回绝对路径，S3 返回 bucket 名。 */
    String describeRoot();

    /**
     * 可选能力：为该 key 生成一个可直接访问的临时签名 URL（对象存储用）。
     * 返回空表示不支持，调用方应回退到 read() 代理字节——本地磁盘就是这条路径。
     */
    default java.util.Optional<String> presignedGetUrl(String key) {
        return java.util.Optional.empty();
    }

    /**
     * 可选能力：存储层自身的健康状态。{@code null} 表示正常；
     * 非空是最近一次初始化/探测失败的原因，健康接口会原样带出。
     */
    default String storageIssue() {
        return null;
    }
}