package com.afs.utils;

import com.luciad.imageio.webp.WebPWriteParam;
import lombok.extern.slf4j.Slf4j;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.FileImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

@Slf4j
public class ImageUtils {
    private static final Path MEDIA_TEMP_ROOT = Path.of(
            System.getenv().getOrDefault("AFS_MEDIA_TEMP_DIR", "/home/ecs-user/work/temp/img"))
            .toAbsolutePath().normalize();

    public static Path mediaTempRoot() {
        return MEDIA_TEMP_ROOT;
    }

    public static void toWebp(String oldFile, String newFile){
        Path source = Path.of(oldFile).toAbsolutePath().normalize();
        Path target = Path.of(newFile).toAbsolutePath().normalize();
        log.info("ImageUtils toWebp oldFile={}, newFile={}", source.getFileName(), target.getFileName());
        ImageWriter writer = null;
        try {
            assertSafePath(source);
            assertSafePath(target);
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("源图片不是普通文件");
            }
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("目标图片已存在");
            }
            // 获取原始文件的编码
            BufferedImage image = ImageIO.read(source.toFile());
            if (image == null) throw new IllegalArgumentException("无法识别图片内容");
            // 创建WebP ImageWriter实例
            writer = ImageIO.getImageWritersByMIMEType("image/webp").next();
            // 配置编码参数
            WebPWriteParam writeParam = new WebPWriteParam(writer.getLocale());
            // 设置压缩模式
            writeParam.setCompressionMode(WebPWriteParam.MODE_DEFAULT);
            // 配置ImageWriter输出
            try (FileImageOutputStream output = new FileImageOutputStream(target.toFile())) {
                writer.setOutput(output);
                // 进行编码，重新生成新图片
                writer.write(null, new IIOImage(image, null, null), writeParam);
            }
        } catch (Exception e) {
            log.error("ImageUtils toWebp error", e);
        } finally {
            if (writer != null) writer.dispose();
        }
    }

    public static String replaceSuffix(String localFile) {
        return replaceSuffix(Path.of(localFile)).toString();
    }

    public static Path replaceSuffix(Path localFile) {
        String fileName = localFile.getFileName().toString();
        int dotIndex = fileName.lastIndexOf('.');
        String base = dotIndex > 0 ? fileName.substring(0, dotIndex) : fileName;
        return localFile.resolveSibling(base + ".webp");
    }

    private static void assertSafePath(Path path) {
        if (!path.startsWith(MEDIA_TEMP_ROOT) || path.equals(MEDIA_TEMP_ROOT)) {
            throw new SecurityException("图片路径超出允许目录");
        }
        if (!MEDIA_TEMP_ROOT.equals(path.getParent())
                || Files.isSymbolicLink(MEDIA_TEMP_ROOT)
                || Files.isSymbolicLink(path)) {
            throw new SecurityException("图片路径不允许");
        }
    }
}
