package com.fzl.gallery.service;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;

import org.springframework.stereotype.Service;

import com.fzl.gallery.error.BadRequestException;

/**
 * 用 JDK 自带的 javax.imageio 做解码 / 缩放 / 重编码，**不引第三方图像库**。
 *
 * <p>为什么不引 Thumbnailator / imgscalr：本项目只需要「等比缩到长边 N、转 JPEG」这一件事，
 * ImageIO + 一个 Graphics2D 双线性插值就够（约 40 行）。引库的代价是：多一个依赖要跟着
 * Spring Boot 的版本管理走、多一份 CVE 面、还要在 README 里解释为什么需要它。
 * 收益只有「代码短一点」，不划算。</p>
 *
 * <p>ImageIO 的已知局限（如实记录）：不支持的格式（HEIC、AVIF）读不出来，
 * CMYK 的 JPEG 解码颜色会偏。这两点在本项目的允许格式（jpeg/png/webp/gif）范围内
 * 都不是问题；真要支持 HEIC 再考虑引库。</p>
 */
@Service
public class ImageProcessingService {

    /** 输出统一 JPEG 质量。0.85 是肉眼几乎无损与体积的常见折中（同图 0.95 体积约 +40%）。 */
    private static final float JPEG_QUALITY = 0.85f;

    /**
     * 试读校验：**不信 content-type，只信能不能真的解码出像素**。
     *
     * <p>为什么必须校验：multipart 的 Content-Type 完全由客户端说了算，把 .exe 改名成 .jpg
     * 再声明 image/jpeg 是最基本的绕过手段。ImageIO.read 返回 null 说明流里根本没有可识别的
     * 图像结构，这才是唯一可信的判断。</p>
     *
     * <p>顺带拿回原始宽高，省一次解码。</p>
     *
     * @throws BadRequestException 不是图片 / 读不出尺寸
     */
    public BufferedImage decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new BadRequestException("文件为空");
        }
        // 用 reader 而不是 ImageIO.read(InputStream)：read(stream) 失败时只返回 null，
        // 分不清「格式不认识」和「流损坏」；用 reader 可以给出更具体的原因。
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (in == null) {
                throw new BadRequestException("无法解析图像：内容不是有效的图片");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new BadRequestException("无法解析图像：内容不是有效的图片");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0) {
                    throw new BadRequestException("图像尺寸非法: " + width + "x" + height);
                }
                ImageReadParam param = reader.getDefaultReadParam();
                BufferedImage image = reader.read(0, param);
                if (image == null) {
                    throw new BadRequestException("无法解析图像：解码失败");
                }
                return image;
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw new BadRequestException("无法解析图像：" + e.getMessage());
        }
    }

    /**
     * 等比缩放到长边不超过 maxEdge，返回 JPEG 字节。
     *
     * <p>maxEdge <= 0 表示不缩放，直接按原尺寸（仍会重编码成 JPEG，
     * 这样三种尺寸的后缀统一是 .jpg，文件服务不用按尺寸猜 Content-Type）。</p>
     *
     * <p>小图不放大：长边已经小于目标值就直接沿用原尺寸。放大只会白白增加字节，
     * 还让"缩略图"看起来比原图糊。</p>
     */
    public byte[] resizeToJpeg(BufferedImage source, int maxEdge) {
        int targetWidth = source.getWidth();
        int targetHeight = source.getHeight();

        if (maxEdge > 0) {
            int longest = Math.max(targetWidth, targetHeight);
            if (longest > maxEdge) {
                double ratio = (double) maxEdge / longest;
                // 至少 1px：极端长图（比如 10000x10）缩完高度会变成 0，ImageIO 会抛异常。
                targetWidth = Math.max(1, (int) Math.round(source.getWidth() * ratio));
                targetHeight = Math.max(1, (int) Math.round(source.getHeight() * ratio));
            }
        }

        BufferedImage canvas = drawTo(source, targetWidth, targetHeight);
        return encodeJpeg(canvas);
    }

    /**
     * 把源图画到目标尺寸的 RGB 画布上。
     *
     * <p>为什么一定要新建 TYPE_INT_RGB 画布：带 alpha 的 PNG / GIF 直接写 JPEG 会抛
     * {@code javax.imageio.IIOException: Bogus input colorspace} 或把透明区变成纯黑；
     * 先铺一层白底再画，比"事后修 alpha"简单得多，视觉上也是正确处理
     * （JPEG 没有透明通道，白底是最常见的合理假设）。</p>
     */
    private BufferedImage drawTo(BufferedImage source, int width, int height) {
        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            // 细节页偶有半透明 PNG，白底比黑底自然。
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, width, height);
            g.drawImage(source, 0, 0, width, height, null);
        } finally {
            // Graphics2D 持有原生资源，必须显式释放；忘掉在高并发下会耗尽 GDI 句柄。
            g.dispose();
        }
        return canvas;
    }

    private byte[] encodeJpeg(BufferedImage image) {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            // JDK 自带 writer，正常不会走到；走到了说明运行环境是裁剪过的 jre。
            throw new IllegalStateException("当前 JRE 没有 JPEG 编码器");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.write(null, new IIOImage(image, null, null), param);
        } catch (IOException e) {
            throw new IllegalStateException("JPEG 编码失败", e);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    /**
     * 校验字节流是否是 ImageIO 能认的图片（给「content-type 是图片但内容不是」的兜底）。
     * 与 {@link #decode} 的区别：这个不保留 BufferedImage，只用后即弃，省内存。
     */
    public boolean isReadableImage(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        try (InputStream in = new ByteArrayInputStream(bytes);
             ImageInputStream iis = ImageIO.createImageInputStream(in)) {
            if (iis == null) {
                return false;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            return readers.hasNext();
        } catch (IOException e) {
            return false;
        }
    }
}