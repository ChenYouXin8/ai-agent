package io.github.chenyouxin8.chenaiagent.tools;

import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * 工具注册。
 *
 * <p>终端执行工具默认不注册（{@code chenmanus.tools.terminal.enabled=false}）：
 * 它是 prompt injection → RCE 的主要入口，只有明确开启时才暴露给模型。
 * 关闭时模型在工具列表里看不到它，也就不存在「被诱导调用」的可能。
 */
@Configuration
public class ToolRegistration {

    @Value("${search-api.api-key}")
    private String searchApiKey;

    @Value("${chenmanus.tools.terminal.enabled:false}")
    private boolean terminalToolEnabled;

    @Bean
    public ToolCallback[] allTools(DefectDetectionTool defectDetectionTool) {
        return ToolCallbacks.from(toolObjects(defectDetectionTool).toArray());
    }

    /**
     * 提供 ToolCallbackProvider bean，供 MCP 风格工具注入使用
     */
    @Bean
    public ToolCallbackProvider toolCallbackProvider(DefectDetectionTool defectDetectionTool) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(toolObjects(defectDetectionTool).toArray())
                .build();
    }

    /** 两处注册共用同一份工具清单，避免「一处关了一处没关」。 */
    private List<Object> toolObjects(DefectDetectionTool defectDetectionTool) {
        List<Object> tools = new ArrayList<>();
        tools.add(new FileOperationTool());
        tools.add(new WebSearchTool(searchApiKey));
        tools.add(new WebScrapingTool());
        tools.add(new ResourceDownloadTool());
        tools.add(new PDFGenerationTool());
        tools.add(new TerminateTool());
        tools.add(defectDetectionTool);
        if (terminalToolEnabled) {
            tools.add(new TerminalOperationTool(true));
        }
        return tools;
    }
}
