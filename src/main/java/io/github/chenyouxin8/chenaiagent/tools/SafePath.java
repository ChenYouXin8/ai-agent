package io.github.chenyouxin8.chenaiagent.tools;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 工具层的文件路径守卫。
 *
 * <p>背景：FileOperationTool / ResourceDownloadTool / PDFGenerationTool 早期都是
 * {@code base + "/" + fileName} 直接拼接。工具入参来自 LLM，而 LLM 的上下文里可能混入
 * 用户输入或被投毒的网页内容——一个 {@code ../../.env} 就能读到模型 Key，
 * 一个 {@code ../../start-local.cmd} 就能覆盖启动脚本。
 *
 * <p>这里统一做三件事：拒绝空名与控制字符、解析后 normalize、结果必须落在 base 目录之内。
 * 绝对路径同样会被拒绝（normalize 后不以 base 开头）。
 */
public final class SafePath {

    private SafePath() {
    }

    /**
     * 把用户提供的文件名解析成 base 目录内的绝对路径。
     *
     * @throws IllegalArgumentException 文件名为空、含控制字符，或解析后逃出 base 目录
     */
    public static Path resolve(String baseDir, String fileName) {
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        if (fileName.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("文件名包含非法控制字符");
        }
        Path base = Paths.get(baseDir).toAbsolutePath().normalize();
        Path candidate = base.resolve(fileName).normalize();
        if (!candidate.startsWith(base)) {
            throw new IllegalArgumentException("非法的文件名：禁止访问目标目录之外（" + fileName + "）");
        }
        return candidate;
    }
}
