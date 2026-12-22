package com.afs.controller;

import com.afs.controller.filter.NoAuth;
import com.afs.service.HttpService;
import com.afs.service.LocalMediaStore;
import com.afs.utils.Coder;
import com.afs.utils.ImageUtils;
import com.afs.utils.LogSanitizer;
import com.afs.utils.ResponseUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/cms")
public class UploadFileController {
    private static final long MAX_IMAGE_BYTES = 25L * 1024L * 1024L;
    private static final String uploadUrl = System.getenv().getOrDefault("AFS_MEDIA_UPLOAD_URL", "");
    private static final String publicBase = System.getenv().getOrDefault("AFS_MEDIA_PUBLIC_BASE_URL", "");


    @Autowired
    HttpService httpService;
    @Autowired(required = false)
    LocalMediaStore localMedia;

    @ResponseBody
    @PostMapping("/upload/image")
    public Object uploadImg(@RequestParam("file") MultipartFile file) throws IOException {
        if (localMedia != null) return ResponseUtils.result(localMedia.save(file, true));
        if (uploadUrl.isBlank() || publicBase.isBlank()) return ResponseUtils.error(-1, "媒体连接器未配置");
        Path localFile = null;
        Path webpFile = null;
        try {
            if (file == null || file.isEmpty()) throw new IOException("上传文件为空");
            if (file.getSize() > MAX_IMAGE_BYTES) throw new IOException("图片不能超过 25MB");
            String contentType = file.getContentType();
            if (contentType != null && !contentType.toLowerCase(Locale.ROOT).startsWith("image/")) {
                throw new IOException("只允许上传图片文件");
            }
            byte[] bytes = file.getBytes();
            String extension = safeImageExtension(file.getOriginalFilename());
            validateImageSignature(bytes, extension);
            String digest = Coder.from(bytes).sha256().asHexLower();
            String fileName = digest + "_" + UUID.randomUUID().toString().replace("-", "") + "." + extension;
            localFile = resolveInsideRoot(fileName);
            webpFile = ImageUtils.replaceSuffix(localFile);
            String url = uploadUrl;
            String path = "img/afs/";
            writeToFeedFile(localFile, bytes);
            ImageUtils.toWebp(localFile.toString(), webpFile.toString());
            Path uploadedFile = Files.isRegularFile(webpFile, LinkOption.NOFOLLOW_LINKS) ? webpFile : localFile;
            httpService.postImg(new FileSystemResource(uploadedFile.toFile()), path, url);
            Map<String, String> map = new HashMap<>();
            map.put("name", displayName(file.getOriginalFilename()));
            map.put("url", publicBase.replaceFirst("/+$", "") + "/" + path + uploadedFile.getFileName());
            return ResponseUtils.result(map);
        } catch (Exception e) {
            log.error("error to uploadFile", e);
            String message = e.getMessage();
            return ResponseUtils.error(-1, message == null || message.isBlank() ? e.toString() : message);
        } finally {
            deleteQuietly(webpFile);
            deleteQuietly(localFile);
        }
    }

    private static String safeImageExtension(String originalFilename) throws IOException {
        String display = displayName(originalFilename);
        int dot = display.lastIndexOf('.');
        String extension = dot >= 0 ? display.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        if (!java.util.Set.of("jpg", "jpeg", "png", "gif", "webp", "bmp").contains(extension)) {
            throw new IOException("不支持的图片类型");
        }
        return extension;
    }

    private static void validateImageSignature(byte[] bytes, String extension) throws IOException {
        boolean valid;
        switch (extension) {
            case "jpg", "jpeg" -> valid = bytes.length >= 3
                    && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff;
            case "png" -> valid = bytes.length >= 8
                    && (bytes[0] & 0xff) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47
                    && bytes[4] == 0x0d && bytes[5] == 0x0a && bytes[6] == 0x1a && bytes[7] == 0x0a;
            case "gif" -> valid = bytes.length >= 6
                    && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == '8'
                    && (bytes[4] == '7' || bytes[4] == '9') && bytes[5] == 'a';
            case "webp" -> valid = bytes.length >= 12
                    && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                    && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
            case "bmp" -> valid = bytes.length >= 2 && bytes[0] == 'B' && bytes[1] == 'M';
            default -> valid = false;
        }
        if (!valid) throw new IOException("文件内容与图片类型不匹配");
    }

    private static String displayName(String originalFilename) {
        String normalized = String.valueOf(originalFilename == null ? "" : originalFilename).replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String baseName = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        String cleaned = LogSanitizer.sanitize(baseName, 120).strip();
        return cleaned.isBlank() ? "upload" : cleaned;
    }

    private static Path resolveInsideRoot(String fileName) throws IOException {
        Path root = ImageUtils.mediaTempRoot();
        Files.createDirectories(root);
        Path target = root.resolve(fileName).normalize();
        if (!target.startsWith(root) || target.equals(root)) {
            throw new SecurityException("非法上传路径");
        }
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(target)
                || (Files.exists(target) && Files.isSymbolicLink(target))) {
            throw new SecurityException("不允许通过符号链接上传");
        }
        return target;
    }

    static void writeToFeedFile(Path target, byte[] bytes) throws IOException {
        Path root = ImageUtils.mediaTempRoot();
        Path normalized = target.toAbsolutePath().normalize();
        if (!normalized.startsWith(root) || normalized.equals(root)) {
            throw new SecurityException("上传目标超出允许目录");
        }
        if (!root.equals(normalized.getParent()) || Files.isSymbolicLink(root) || Files.isSymbolicLink(normalized)) {
            throw new SecurityException("上传目标目录不允许");
        }
        try (var out = Files.newOutputStream(normalized, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            out.write(bytes);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) return;
        try {
            Path normalized = path.toAbsolutePath().normalize();
            Path root = ImageUtils.mediaTempRoot();
            if (normalized.startsWith(root) && !normalized.equals(root) && root.equals(normalized.getParent())) {
                Files.deleteIfExists(normalized);
            }
        } catch (Exception ignored) {
            // Best-effort cleanup only within the fixed temporary directory.
        }
    }
}
