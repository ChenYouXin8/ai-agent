package io.github.chenyouxin8.chenaiagent.task;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;

@Service
public class ArtifactAccessService {

    private final Path root;

    public ArtifactAccessService(
            @Value("${chenmanus.artifacts.allowed-root:./data}") String root
    ) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    public Artifact find(ChenTask task, String artifactId) {
        return task.getArtifacts().stream()
                .filter(artifact -> artifact.getArtifactId().equals(artifactId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "产物不存在"));
    }

    public Resource resolve(Artifact artifact) {
        String path = artifact.getPath();
        if (path == null || path.isBlank() || path.startsWith("http://") || path.startsWith("https://")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该产物没有可直接下载的本地文件");
        }

        try {
            return new FileSystemResource(resolveWithinRoot(path));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    /**
     * 校验任意路径必须位于允许根目录内且为普通文件，返回解析后的真实路径。
     *
     * <p>与 {@link #resolve(Artifact)} 使用同一套规则，供质检等「直接传路径」的入口复用，
     * 避免各处各写一份路径校验。越界、目录穿越、绝对路径逃逸、非普通文件一律拒绝。
     */
    public Path resolveWithinRoot(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("路径不能为空");
        }
        if (rawPath.startsWith("http://") || rawPath.startsWith("https://")) {
            throw new IllegalArgumentException("只接受本地文件路径");
        }

        try {
            Path realRoot = root.toRealPath();
            Path candidate = Path.of(rawPath).toAbsolutePath().normalize();
            if (!Files.exists(candidate) || !Files.isRegularFile(candidate)) {
                throw new IllegalArgumentException("文件不存在");
            }
            Path realCandidate = candidate.toRealPath();
            if (!realCandidate.startsWith(realRoot)) {
                throw new IllegalArgumentException("路径不在允许的目录内");
            }
            return realCandidate;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("无法读取文件");
        }
    }
}
