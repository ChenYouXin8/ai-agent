package io.github.chenyouxin8.chenaiagent.tools;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工具注册：终端执行工具默认不出现在模型的工具清单里。
 *
 * <p>「不注册」比「注册了但拒绝执行」更彻底——模型看不到这个工具，就不存在被诱导调用的可能。
 */
class ToolRegistrationTest {

    private List<String> toolNames(boolean terminalEnabled) {
        ToolRegistration registration = new ToolRegistration();
        ReflectionTestUtils.setField(registration, "searchApiKey", "dummy-search-key");
        ReflectionTestUtils.setField(registration, "terminalToolEnabled", terminalEnabled);
        ToolCallback[] tools = registration.allTools(new DefectDetectionTool("http://127.0.0.1:8010"));
        return Arrays.stream(tools)
                .map(callback -> callback.getToolDefinition().name())
                .toList();
    }

    @Test
    void terminalToolIsHiddenByDefault() {
        List<String> names = toolNames(false);
        assertFalse(names.contains("executeTerminalCommand"), names.toString());
        // 其余工具仍在，确认不是整体注册失败
        assertTrue(names.contains("readFile"), names.toString());
        assertTrue(names.contains("detectDefects"), names.toString());
    }

    @Test
    void terminalToolAppearsOnlyWhenEnabled() {
        List<String> names = toolNames(true);
        assertTrue(names.contains("executeTerminalCommand"), names.toString());
    }
}
