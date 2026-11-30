package io.github.chenyouxin8.chenaiagent.quality;

import io.github.chenyouxin8.chenaiagent.task.ApprovalStatus;
import io.github.chenyouxin8.chenaiagent.task.ChenTask;
import io.github.chenyouxin8.chenaiagent.task.QualityReportValidator;
import io.github.chenyouxin8.chenaiagent.task.StepGatePolicy;
import io.github.chenyouxin8.chenaiagent.task.StepStatus;
import io.github.chenyouxin8.chenaiagent.task.TaskEvent;
import io.github.chenyouxin8.chenaiagent.task.TaskEventType;
import io.github.chenyouxin8.chenaiagent.task.TaskManager;
import io.github.chenyouxin8.chenaiagent.task.TaskStep;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 质检审批策略：把「每次必审」改成「可疑才审」。
 *
 * <p>原实现把人工复核闸门写死为 {@link ApprovalStatus#PENDING}，每张图都要人点一次批准。
 * 产线上良品占多数，这个设计等于把人变成流水线的一个环节，不可交付。
 *
 * <p>现在的判定规则（全部基于执行步已经落盘的报告，不额外调模型）：
 * <table>
 *   <tr><th>条件</th><th>结论</th><th>理由</th></tr>
 *   <tr><td>报告缺字段 / 解析失败</td><td>需审批</td><td>无法判定就交给人，不做乐观假设</td></tr>
 *   <tr><td>检出裂纹</td><td>需审批</td><td>结构性缺陷，漏判代价最高</td></tr>
 *   <tr><td>空检出</td><td>自动放行</td><td>报告已写明「建议人工抽样确认」，抽样是离线统计动作，不该阻塞任务</td></tr>
 *   <tr><td>任一类最高置信度低于阈值</td><td>需审批</td><td>模型自己都不确定</td></tr>
 *   <tr><td>处置结论含「报废」</td><td>需审批</td><td>判废是最贵的决策，必须留人签字</td></tr>
 *   <tr><td>其余（有检出、无裂纹、置信度达标、仅返工）</td><td>自动放行</td><td>可自动流转</td></tr>
 * </table>
 *
 * <p>自动放行的实现方式是把闸门步骤标记为 {@link StepStatus#SKIPPED}：
 * 运行时因此不会执行它，省掉一次 LLM 调用（单张耗时约减半）。
 * 放行原因写入 {@code approvalNote}，事件流里也留一条，保证可追溯。
 */
@Component
public class QualityApprovalPolicy implements StepGatePolicy {

    private static final Pattern THRESHOLD = Pattern.compile("低置信度复核阈值[：:]\\s*([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern TOTAL = Pattern.compile("检出总数[^0-9]{0,12}(\\d+)");
    /** 报告里的类别行形如「擦花: 1 个，最高置信度 0.4944」，同时抓数量与置信度。 */
    private static final String CLASS_LINE_TEMPLATE = "%s[^\\n]{0,24}?(\\d+)\\s*个[^\\n]{0,24}?(\\d+\\.\\d+)";
    private static final String[] CLASS_LABELS = {"擦花", "碰凹", "起皮", "漏底", "脏点", "裂纹"};

    private final TaskManager taskManager;

    public QualityApprovalPolicy(TaskManager taskManager) {
        this.taskManager = taskManager;
    }

    @Override
    public void adjust(ChenTask task) {
        if (task == null || task.getPrompt() == null
                || !task.getPrompt().contains(QualityReportValidator.SCENE_MARKER)) {
            return;
        }
        TaskStep gate = task.getSteps().stream()
                .filter(step -> step.getApprovalStatus() == ApprovalStatus.PENDING)
                .filter(step -> step.getStatus() == StepStatus.PENDING)
                .filter(step -> step.getSequence() > 1)
                .findFirst()
                .orElse(null);
        if (gate == null) return;

        TaskStep reportStep = task.getSteps().stream()
                .filter(step -> step.getSequence() == 1)
                .filter(step -> step.getStatus() == StepStatus.COMPLETED)
                .filter(step -> step.getOutput() != null && !step.getOutput().isBlank())
                .findFirst()
                .orElse(null);
        if (reportStep == null) return; // 执行步还没产出，等下一轮

        Decision decision = decide(reportStep.getOutput(), thresholdOf(task.getPrompt()));
        if (decision.autoRelease()) {
            gate.setApprovalStatus(ApprovalStatus.APPROVED);
            gate.setStatus(StepStatus.SKIPPED);
            gate.setApprovalNote("系统自动放行：" + decision.reason());
            taskManager.save(task);
            taskManager.publish(new TaskEvent(task.getTaskId(), TaskEventType.MESSAGE, gate.getStepId(),
                    "自动放行「" + gate.getTitle() + "」：" + decision.reason()));
        }
        // 需要审批时保持 PENDING，由运行时切到 WAITING_USER 等人处理
    }

    /** 判定结果，便于单测直接断言，不必构造整个运行时。 */
    public record Decision(boolean autoRelease, String reason) {
    }

    static Decision decide(String report, double threshold) {
        if (report == null || report.isBlank()) {
            return new Decision(false, "报告为空");
        }
        Matcher totalMatcher = TOTAL.matcher(report);
        if (!totalMatcher.find()) {
            return new Decision(false, "报告缺少可解析的检出总数");
        }
        int total = Integer.parseInt(totalMatcher.group(1));

        Map<String, int[]> counts = new LinkedHashMap<>();
        Map<String, Double> confidences = new LinkedHashMap<>();
        for (String label : CLASS_LABELS) {
            Matcher matcher = Pattern.compile(CLASS_LINE_TEMPLATE.formatted(label)).matcher(report);
            if (!matcher.find()) {
                return new Decision(false, "报告缺少类别「" + label + "」的可解析数量");
            }
            counts.put(label, new int[]{Integer.parseInt(matcher.group(1))});
            confidences.put(label, Double.parseDouble(matcher.group(2)));
        }

        if (counts.get("裂纹")[0] > 0) {
            return new Decision(false, "检出裂纹，必须人工确认");
        }
        if (total == 0) {
            return new Decision(true, "空检出，报告已要求人工抽样确认");
        }
        for (String label : CLASS_LABELS) {
            int count = counts.get(label)[0];
            if (count > 0 && confidences.get(label) < threshold) {
                return new Decision(false,
                        "%s 最高置信度 %.4f 低于阈值 %.2f".formatted(label, confidences.get(label), threshold));
            }
        }
        if (report.contains("报废")) {
            return new Decision(false, "处置结论含报废，判废需人工签字");
        }
        return new Decision(true, "无裂纹、置信度达标、处置仅返工");
    }

    /** 阈值写在提示词里，与 Agent 用的是同一个数；解析失败时用控制器默认值 0.60。 */
    static double thresholdOf(String prompt) {
        if (prompt == null) return 0.60;
        Matcher matcher = THRESHOLD.matcher(prompt);
        return matcher.find() ? Double.parseDouble(matcher.group(1)) : 0.60;
    }
}
