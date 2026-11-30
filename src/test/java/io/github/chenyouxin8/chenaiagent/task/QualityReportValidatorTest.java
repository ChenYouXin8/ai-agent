package io.github.chenyouxin8.chenaiagent.task;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 质检验收器：重点验证「验收对象是最终执行步」这条规则。
 *
 * <p>回归背景：执行步可能提前收尾（只回一句「任务已完成」），运行时会追加「补救与修正」，
 * 真正的报告落在第 3 步。早期实现固定读第 1 步，导致补救永远无效、任务被判 FAILED。
 */
class QualityReportValidatorTest {

    private final QualityReportValidator validator = new QualityReportValidator();

    private static final String FULL_REPORT = """
            ## 质检报告
            - 批次号: B1
            - 检出总数: 1
            - 擦花: 0 个，最高置信度 0.00
            - 碰凹: 0 个，最高置信度 0.00
            - 起皮: 0 个，最高置信度 0.00
            - 漏底: 0 个，最高置信度 0.00
            - 脏点: 0 个，最高置信度 0.00
            - 裂纹: 1 个，最高置信度 0.8368
            - 处置结论: 返工 / 报废
            """;

    private static final String EMPTY_REPORT = """
            ## 质检报告
            - 批次号: B2
            - 检出总数: 0
            - 擦花: 0 个，最高置信度 0.00
            - 碰凹: 0 个，最高置信度 0.00
            - 起皮: 0 个，最高置信度 0.00
            - 漏底: 0 个，最高置信度 0.00
            - 脏点: 0 个，最高置信度 0.00
            - 裂纹: 0 个，最高置信度 0.00
            - **处置结论**: 未检出缺陷，建议人工抽样确认
            """;

    private static ChenTask taskWith(TaskStep... steps) {
        ChenTask task = new ChenTask("task_test", "【工业铝型材表面质检任务】");
        for (TaskStep step : steps) {
            task.getSteps().add(step);
        }
        return task;
    }

    private static TaskStep step(int sequence, String output) {
        TaskStep step = new TaskStep("s" + sequence, sequence, "步骤" + sequence, "");
        step.setOutput(output);
        step.setStatus(StepStatus.COMPLETED);
        return step;
    }

    private static TaskStep gate(int sequence, String output, ApprovalStatus status) {
        TaskStep step = new TaskStep("s" + sequence, sequence, "人工复核确认", "",
                false, java.util.List.of(1), status);
        step.setOutput(output);
        step.setStatus(StepStatus.COMPLETED);
        return step;
    }

    @Test
    void supportsOnlyQualityScene() {
        assertTrue(validator.supports(taskWith(step(1, FULL_REPORT))));
        assertFalse(validator.supports(new ChenTask("t", "普通任务")));
        assertFalse(validator.supports(null));
    }

    @Test
    void passesWhenFirstStepIsTheReport() {
        ReviewDecision decision = validator.validate(taskWith(
                step(1, FULL_REPORT),
                gate(2, "人工复核：已批准，处置返工", ApprovalStatus.APPROVED)));
        assertTrue(decision.passed(), decision.feedback());
    }

    @Test
    void passesWhenRepairStepCarriesTheReport() {
        ReviewDecision decision = validator.validate(taskWith(
                step(1, "任务已经完成，质检报告已生成。"),
                gate(2, "人工复核：已批准", ApprovalStatus.APPROVED),
                step(3, FULL_REPORT)));
        assertTrue(decision.passed(), decision.feedback());
        assertTrue(decision.feedback().contains("第 3 步"), decision.feedback());
    }

    @Test
    void ignoresFabricatedNumbersInApprovalGate() {
        // 复核步编造了完整数字，但它不是报告来源；执行步空手而归时必须判失败
        ReviewDecision decision = validator.validate(taskWith(
                step(1, "任务已经完成。"),
                gate(2, FULL_REPORT, ApprovalStatus.APPROVED)));
        assertFalse(decision.passed());
        assertTrue(decision.missingItems().contains("缺少检出总数"), decision.missingItems());
    }

    @Test
    void rejectsEmptyDetectionWithoutManualReview() {
        String report = EMPTY_REPORT.replace("未检出缺陷，建议人工抽样确认", "本批次全部合格");
        ReviewDecision decision = validator.validate(taskWith(step(1, report)));
        assertFalse(decision.passed());
        assertTrue(decision.missingItems().contains("合格"), decision.missingItems());
    }

    @Test
    void acceptsEmptyDetectionWithManualReview() {
        ReviewDecision decision = validator.validate(taskWith(step(1, EMPTY_REPORT)));
        assertTrue(decision.passed(), decision.feedback());
    }

    @Test
    void caveatMentioningForbiddenWordsIsAllowed() {
        // 真实报告会写「未检出不代表合格或放行」，这是正确表述，不能判违规
        String report = EMPTY_REPORT + "\n**备注**：本次检测未发现任何缺陷，未检出不代表合格或放行，必须人工抽样确认。\n";
        ReviewDecision decision = validator.validate(taskWith(step(1, report)));
        assertTrue(decision.passed(), decision.feedback() + " / " + decision.missingItems());
    }

    @Test
    void forbiddenWordInDispositionStillFails() {
        // 但处置结论里出现「合格」必须拦下
        String report = EMPTY_REPORT.replace("未检出缺陷，建议人工抽样确认", "本批次产品合格，建议人工抽样确认");
        ReviewDecision decision = validator.validate(taskWith(step(1, report)));
        assertFalse(decision.passed());
        assertTrue(decision.missingItems().contains("合格"), decision.missingItems());
    }

    @Test
    void negatedMentionsNextToConclusionAreIgnored() {
        // 真实模型会写成「- 处置结论：未检出…（空检不代表可免检流转）」+「- 全文无「合格」「放行」字样」
        String report = EMPTY_REPORT.replace("未检出缺陷，建议人工抽样确认",
                "**未检出缺陷，建议人工抽样确认**（空检不代表可免检流转，需人工兜底）\n- 全文无「合格」「放行」字样");
        ReviewDecision decision = validator.validate(taskWith(step(1, report)));
        assertTrue(decision.passed(), decision.feedback() + " / " + decision.missingItems());
    }

    @Test
    void affirmedWordInSameParagraphStillFails() {
        // 否定词在别处、禁词本身被肯定使用，仍要拦下
        String report = EMPTY_REPORT.replace("未检出缺陷，建议人工抽样确认",
                "**未检出缺陷**（不代表无需复核），本批次判定合格");
        ReviewDecision decision = validator.validate(taskWith(step(1, report)));
        assertFalse(decision.passed());
        assertTrue(decision.missingItems().contains("合格"), decision.missingItems());
    }
}
