package io.github.chenyouxin8.chenaiagent.quality;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 质检图片暂存：接收前端上传的图片，落盘到本地上传目录，并把 UUID 映射回绝对路径。
 *
 * <p>存在的理由：缺陷检测服务只接受「本机可读的绝对路径」，浏览器拿不到这种路径。
 * 因此由后端接住文件、写入固定目录，再把绝对路径同时交给检测服务与 Agent 提示词。
 *
 * <p>安全边界：图片 ID 只接受 32 位十六进制，解析结果必须落在上传目录内，
 * 避免借图片回显接口读取服务器上的任意文件。
 */
@Component
public class QualityImageStore {

    private static final Pattern ID_PATTERN = Pattern.compile("^[0-9a-f]{32}$");
    private static final Set<String> ALLOWED_EXT = Set.of("jpg", "jpeg", "png", "bmp", "webp");
    private static final long MAX_BYTES = 20L * 1024 * 1024;

    private final Path root;

    public QualityImageStore(
            @Value("${chenmanus.quality.upload-dir:./data/quality-uploads}") String uploadDir) {
        this.root = Paths.get(uploadDir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new UncheckedIOException("无法创建质检图片目录: " + root, e);
        }
    }

    /** 保存上传图片，返回可供检测服务与前端使用的标识。 */
    public StoredImage save(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("图片不能为空");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new IllegalArgumentException("图片超过 20MB 限制");
        }
        String ext = extensionOf(file.getOriginalFilename());
        if (!ALLOWED_EXT.contains(ext)) {
            throw new IllegalArgumentException("仅支持 jpg / jpeg / png / bmp / webp");
        }
        if (!matchesSignature(ext, file)) {
            throw new IllegalArgumentException("文件内容不是有效的图片，或与扩展名不匹配");
        }
        String imageId = UUID.randomUUID().toString().replace("-", "");
        Path target = root.resolve(imageId + "." + ext).normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("非法文件名");
        }
        try {
            file.transferTo(target.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException("保存质检图片失败", e);
        }
        return new StoredImage(imageId, target.toString(), file.getSize(), file.getOriginalFilename());
    }

    /** 由图片 ID 还原绝对路径；ID 非法或文件不存在时抛 IllegalArgumentException。 */
    public Path resolve(String imageId) {
        if (imageId == null || !ID_PATTERN.matcher(imageId).matches()) {
            throw new IllegalArgumentException("非法的图片 ID");
        }
        for (String ext : ALLOWED_EXT) {
            Path candidate = root.resolve(imageId + "." + ext).normalize();
            if (candidate.startsWith(root) && Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("图片不存在或已过期：" + imageId);
    }

    /** 按扩展名推断响应 Content-Type。 */
    public String mediaType(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".bmp")) return "image/bmp";
        if (name.endsWith(".webp")) return "image/webp";
        return "image/jpeg";
    }

    /** 文件头魔数校验：扩展名可伪造，至少要确认内容真的是对应图片格式。 */
    private boolean matchesSignature(String ext, MultipartFile file) {
        byte[] header;
        try (InputStream in = file.getInputStream()) {
            header = in.readNBytes(12);
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取上传文件", e);
        }
        return switch (ext) {
            case "jpg", "jpeg" -> header.length >= 3
                    && (header[0] & 0xFF) == 0xFF && (header[1] & 0xFF) == 0xD8 && (header[2] & 0xFF) == 0xFF;
            case "png" -> header.length >= 8
                    && (header[0] & 0xFF) == 0x89 && header[1] == 'P' && header[2] == 'N' && header[3] == 'G'
                    && header[4] == 0x0D && header[5] == 0x0A && header[6] == 0x1A && header[7] == 0x0A;
            case "bmp" -> header.length >= 2 && header[0] == 'B' && header[1] == 'M';
            case "webp" -> header.length >= 12
                    && header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                    && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P';
            default -> false;
        };
    }

    private String extensionOf(String filename) {
        if (filename == null) return "";
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public record StoredImage(String imageId, String absolutePath, long size, String originalName) {
    }
}
