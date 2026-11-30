package io.github.chenyouxin8.chenaiagent.tools;

import cn.hutool.core.io.FileUtil;
import io.github.chenyouxin8.chenaiagent.constant.FileConstant;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.nio.file.Path;

/**
 * 文件读写工具。
 *
 * <p>安全约束：文件名经 {@link SafePath} 解析，只允许落在 {@code tmp/file/} 之内。
 * 早期实现直接拼接字符串，{@code ../../.env} 即可读取模型密钥。
 */
public class FileOperationTool {

    private final String fileDir = FileConstant.FILE_SAVE_DIR + "/file";

    @Tool(description = "Read content from a file")
    public String readFile(@ToolParam(description = "Name of the file to read") String fileName) {
        try {
            Path path = SafePath.resolve(fileDir, fileName);
            return FileUtil.readUtf8String(path.toString());
        } catch (IllegalArgumentException e) {
            return "Error: " + e.getMessage();
        } catch (Exception e) {
            return "Error reading file: " + e.getMessage();
        }
    }

    @Tool(description = "Write content to a file")
    public String writeFile(
            @ToolParam(description = "Name of the file to write") String fileName,
            @ToolParam(description = "Content to write to the file") String content) {
        try {
            Path path = SafePath.resolve(fileDir, fileName);
            FileUtil.mkdir(fileDir);
            FileUtil.writeUtf8String(content, path.toString());
            return "File written successfully to: " + path;
        } catch (IllegalArgumentException e) {
            return "Error: " + e.getMessage();
        } catch (Exception e) {
            return "Error writing to file: " + e.getMessage();
        }
    }
}
