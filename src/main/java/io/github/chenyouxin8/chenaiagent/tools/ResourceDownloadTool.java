package io.github.chenyouxin8.chenaiagent.tools;

import cn.hutool.core.io.FileUtil;
import cn.hutool.http.HttpUtil;
import io.github.chenyouxin8.chenaiagent.constant.FileConstant;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.File;
import java.nio.file.Path;

/**
 * 资源下载工具。
 *
 * <p>安全约束：落盘路径经 {@link SafePath} 解析，只允许落在 {@code tmp/download/} 之内。
 * 早期实现直接拼接文件名，可把内容写到任意位置（例如覆盖启动脚本）。
 */
public class ResourceDownloadTool {

    private final String fileDir = FileConstant.FILE_SAVE_DIR + "/download";

    @Tool(description = "Download a resource from a given URL")
    public String downloadResource(
            @ToolParam(description = "URL of the resource to download") String url,
            @ToolParam(description = "Name of the file to save the downloaded resource") String fileName) {
        try {
            Path target = SafePath.resolve(fileDir, fileName);
            FileUtil.mkdir(fileDir);
            HttpUtil.downloadFile(url, new File(target.toString()));
            return "Resource downloaded successfully to: " + target;
        } catch (IllegalArgumentException e) {
            return "Error: " + e.getMessage();
        } catch (Exception e) {
            return "Error downloading resource: " + e.getMessage();
        }
    }
}
