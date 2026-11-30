package io.github.chenyouxin8.chenaiagent.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 终端命令执行工具。
 *
 * <p><b>默认关闭</b>（{@code chenmanus.tools.terminal.enabled=false}）。原因：Agent 的入参来自
 * LLM，而 LLM 上下文可能被用户输入或被投毒的网页内容污染；只要「能写文件」+「能执行解释器」
 * 同时存在，就构成 prompt injection → RCE 的完整链路。关闭时该工具不会被注册给模型。
 *
 * <p>开启后仍有三层限制：
 * <ol>
 *   <li>只读诊断类白名单（见 {@link #ALLOWED_COMMANDS}），不含解释器、下载器与写操作</li>
 *   <li>禁止 {@code & | ; ` < > $ ( ) [ ] { } \ " '} 等连接符与重定向</li>
 *   <li>单条命令 30 秒超时</li>
 * </ol>
 */
public class TerminalOperationTool {

    private final boolean enabled;

    public TerminalOperationTool() {
        this(false);
    }

    public TerminalOperationTool(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * 预编译正则，禁止连接符/重定向
     */
    private static final Pattern FORBIDDEN_PATTERN = Pattern.compile(
            "[&|;`<>$()\\[\\]{}\\\\\"\']|>>|<<|2>|\\|\\s*\\w"
    );

    /**
     * 命令白名单（命令名 -> 允许的参数正则）。
     *
     * <p>只保留**只读诊断类**命令。以下命令已从白名单移除，原因是它们与「写文件」组合后
     * 等价于远程代码执行，或被用于外带数据：
     * <ul>
     *   <li>{@code python / python3 / node / java / javac / mvn / npm}：解释器与构建工具，
     *       先写一个脚本再执行即可绕过所有参数校验</li>
     *   <li>{@code curl}：可访问任意地址（SSRF）并把响应外带</li>
     *   <li>{@code type}：可读取工作目录下的任意文件（例如 .env）</li>
     *   <li>{@code git pull/push/clone/fetch/stash}：可拉取外部代码或把本地内容推送出去</li>
     * </ul>
     */
    @SuppressWarnings("deprecation")
    private static final List<CommandRule> ALLOWED_COMMANDS = List.of(
            // === 只读诊断 ===
            new CommandRule("ipconfig", Pattern.compile("^(/all|/release|/renew|/flushdns)?\\s*$")),
            new CommandRule("dir", Pattern.compile("^[^\"/:*?<>|]+(\\s+/[a-z]+)?\\s*$")),
            new CommandRule("ping", Pattern.compile("^[-:\\\\w.]+\\s+(-n\\s+\\d+\\s+)?(-w\\s+\\d+\\s+)?$")),
            new CommandRule("tracert", Pattern.compile("^[-:\\\\w.]+\\s*$")),
            new CommandRule("nslookup", Pattern.compile("^[-:\\\\w.]*\\s*$")),
            new CommandRule("netstat", Pattern.compile("^(-an|-ao|-ano|-r)?\\s*$")),
            new CommandRule("systeminfo", Pattern.compile("^\\s*$")),
            new CommandRule("tasklist", Pattern.compile("^(/fi\\s+\"[^\"]*\")?\\s*$")),
            new CommandRule("hostname", Pattern.compile("^\\s*$")),

            // === Git 只读 ===
            new CommandRule("git", Pattern.compile("^(status|log|branch|diff)(-v)?\\s*$"))
    );

    private record CommandRule(String name, Pattern argsPattern) {}

    @Tool(description = "Execute a safe whitelisted command in the terminal")
    public String executeTerminalCommand(
            @ToolParam(description = "Command to execute (must be in whitelist)") String command) {

        // 0. 基础合法性检查
        if (!enabled) {
            return "Error: 终端工具已禁用（chenmanus.tools.terminal.enabled=false），无法执行任何命令";
        }
        if (command == null || command.isBlank()) {
            return "Error: Command cannot be empty";
        }

        String trimmed = command.trim();

        // 1. 检查是否包含禁止字符
        if (FORBIDDEN_PATTERN.matcher(trimmed).find()) {
            return "Error: Command contains forbidden characters (shell operators, redirects, or quotes are not allowed)";
        }

        // 2. 提取命令名
        String[] parts = trimmed.split("\\s+");
        String cmdName = parts[0].toLowerCase();

        // 3. 白名单匹配
        CommandRule matchedRule = ALLOWED_COMMANDS.stream()
                .filter(r -> r.name().equals(cmdName))
                .findFirst()
                .orElse(null);

        if (matchedRule == null) {
            return "Error: Command '" + cmdName + "' is not in the whitelist. Allowed commands: " +
                    ALLOWED_COMMANDS.stream().map(r -> r.name).reduce((a, b) -> a + ", " + b).orElse("");
        }

        // 4. 参数格式检查
        String args = parts.length > 1 ? trimmed.substring(cmdName.length()) : "";
        if (!matchedRule.argsPattern().matcher(args).matches()) {
            return "Error: Invalid arguments for command '" + cmdName + "'";
        }

        // 5. 执行命令
        StringBuilder output = new StringBuilder();
        try {
            ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/c", trimmed);
            builder.redirectErrorStream(true);
            builder.redirectInput(ProcessBuilder.Redirect.INHERIT);

            Process process = builder.start();

            // 30 秒超时
            boolean finished = process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return "Error: Command timed out after 30 seconds";
            }

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                int lineCount = 0;
                while ((line = reader.readLine()) != null && lineCount < 200) {
                    output.append(line).append("\n");
                    lineCount++;
                }
                if (lineCount >= 200) {
                    output.append("\n[Output truncated to 200 lines]\n");
                }
            }

            int exitCode = process.exitValue();
            if (exitCode != 0) {
                if (output.length() == 0) {
                    output.append("Command exited with code ").append(exitCode);
                }
            }
        } catch (IOException e) {
            return "Error executing command: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Error: Command execution was interrupted";
        }

        return output.toString();
    }
}