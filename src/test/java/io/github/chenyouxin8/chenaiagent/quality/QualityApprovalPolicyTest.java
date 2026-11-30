package io.github.chenyouxin8.chenaiagent.quality;

import io.github.chenyouxin8.chenaiagent.task.ApprovalStatus;
import io.github.chenyouxin8.chenaiagent.task.ChenTask;
import io.github.chenyouxin8.chenaiagent.task.QualityReportValidator;
import io.github.chenyouxin8.chenaiagent.task.StepStatus;
import io.github.chenyouxin8.chenaiagent.task.TaskManager;
import io.github.chenyouxin8.chenaiagent.task.TaskStep;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 审批策略：把「每次必审」改成「可疑才审」之后，判定规则必须可测、可解释。
 */
class QualityApprovalPolicyTest {

    private final TaskManager taskManager = mock(TaskManager.class);
    private final QualityApprovalPolicy policy = new QualityApprovalPolicy(taskManager);

    private static String report(int total, int scratches, double scratchConf,
                                 int cracks, double crackConf, String disposition) {
        return """
                ## 质检报告
                - 检出总数: %d
                - 擦花: %d 个，最高置信度 %.4f
                - 碰凹: 0 个，最高置信度 0.00
                - 起皮: 0 个，最高置信度 0.00
                - 漏底: 0 个，最高置信度 0.00
                - 脏点: 0 个，最高置信度 0.00
                - 裂纹: %d 个，最高置信度 %.4f
                - 处置结论: %s
                """.formatted(total, scratches, scratchConf, cracks, crackConf, disposition);
    }

    @Test
    void emptyDetectionIsReleased() {
        var decision = QualityApprovalPolicy.decide(
                report(0, 0, 0.0, 0, 0.0, "未检出缺陷，建议人工抽样确认"), 0.60);
        assertTrue(decision.autoRelease(), decision.reason());
    }

    @Test
    void cracksAlwaysNeedHuman() {
        var decision = QualityApprovalPolicy.decide(report(1, 0, 0.0, 1, 0.8368, "返工 / 报废"), 0.60);
        assertFalse(decision.autoRelease());
        assertTrue(decision.reason().contains("裂纹"), decision.reason());
    }

    @Test
    void lowConfidenceNeedsHuman() {
        var decision = QualityApprovalPolicy.decide(report(1, 1, 0.4944, 0, 0.0, "返工"), 0.60);
        assertFalse(decision.autoRelease());
        assertTrue(decision.reason().contains("低于阈值"), decision.reason());
    }

    @Test
    void scrapNeedsHumanEvenWhenConfident() {
        var decision = QualityApprovalPolicy.decide(report(1, 1, 0.9123, 0, 0.0, "返工 / 报废"), 0.60);
        assertFalse(decision.autoRelease());
        assertTrue(decision.reason().contains("报废"), decision.reason());
    }

    @Test
    void confidentReworkIsReleased() {
        var decision = QualityApprovalPolicy.decide(report(1, 1, 0.9123, 0, 0.0, "返工"), 0.60);
        assertTrue(decision.autoRelease(), decision.reason());
    }

    @Test
    void unparsableReportFallsBackToHuman() {
        var decision = QualityApprovalPolicy.decide("任务已经完成，质检报告已生成。", 0.60);
        assertFalse(decision.autoRelease());
        assertTrue(decision.reason().contains("检出总数"), decision.reason());
    }

    @Test
    void thresholdComesFromPrompt() {
        assertEquals(0.75, QualityApprovalPolicy.thresholdOf("低置信度复核阈值：0.75\n"), 1e-9);
        assertEquals(0.60, QualityApprovalPolicy.thresholdOf("没有阈值字段"), 1e-9);
    }

    @Test
    void emptyDetectionSkipsTheGateStep() {
        ChenTask task = qualityTask(report(0, 0, 0.0, 0, 0.0, "未检出缺陷，建议人工抽样确认"));
        policy.adjust(task);

        TaskStep gate = task.getSteps().get(1);
        assertEquals(StepStatus.SKIPPED, gate.getStatus());
        assertEquals(ApprovalStatus.APPROVED, gate.getApprovalStatus());
        assertTrue(gate.getApprovalNote().contains("自动放行"), gate.getApprovalNote());
    }

    @Test
    void crackCaseKeepsWaitingForHuman() {
        ChenTask task = qualityTask(report(1, 0, 0.0, 1, 0.8368, "返工 / 报废"));
        policy.adjust(task);

        TaskStep gate = task.getSteps().get(1);
        assertEquals(StepStatus.PENDING, gate.getStatus());
        assertEquals(ApprovalStatus.PENDING, gate.getApprovalStatus());
    }

    @Test
    void unrelatedTaskIsUntouched() {
        ChenTask task = new ChenTask("t1", "帮我写一份周报");
        TaskStep gate = new TaskStep("s2", 2, "人工复核", "", false, java.util.List.of(1), ApprovalStatus.PENDING);
        task.getSteps().add(gate);
        policy.adjust(task);
        assertEquals(StepStatus.PENDING, gate.getStatus());
    }

    private ChenTask qualityTask(String report) {
        ChenTask task = new ChenTask("task_q", QualityReportValidator.SCENE_MARKER + "\n低置信度复核阈值：0.60");
        TaskStep exec = new TaskStep("s1", 1, "质检执行", "");
        exec.setStatus(StepStatus.COMPLETED);
        exec.setOutput(report);
        task.getSteps().add(exec);
        task.getSteps().add(new TaskStep("s2", 2, "人工复核确认", "",
                false, java.util.List.of(1), ApprovalStatus.PENDING));
        return task;
    }
}
