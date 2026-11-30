package io.github.chenyouxin8.chenaiagent.task;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 黄金样本回归：把真实 LLM 产出的报告冻结成 fixture，断言验收结论不变。
 *
 * <p>为什么需要它：`QualityReportValidator` 的核心承诺是「同一份报告永远得到同一个结论」。
 * 但这句话只有被测试锁住才成立——一旦有人改了提示词、改了类别关键字、改了空检出规则，
 * 真实报告的格式或验收口径就会漂移，而单元测试里的手写样例往往发现不了。
 *
 * <p>样本来源：`scripts/quality-batch-eval.py` 批量跑出的真实报告，去掉了服务器本地路径。
 * 更新方式：跑一次批量评测，挑代表性报告覆盖 fixture 并同步 expected.json。
 *
 * <p>这个测试不联网、不调模型，可以直接在 CI 里跑。
 */
class QualityGoldenSampleTest {

    private static final String SCENE_MARKER = "【工业铝型材表面质检任务】";
    private final QualityReportValidator validator = new QualityReportValidator();
    private final ObjectMapper mapper = new ObjectMapper();

    /** 一条黄金样本的期望结论。 */
    public record Expectation(String file, String note, boolean passed, List<String> missingContains) {
    }

    @Test
    void goldenReportsKeepTheirVerdict() throws Exception {
        List<Expectation> expectations = loadExpectations();
        assertTrue(expectations.size() >= 3, "黄金样本不应少于 3 条");

        for (Expectation expectation : expectations) {
            String report = readFixture(expectation.file());
            ReviewDecision decision = validator.validate(taskOf(report));

            assertEquals(expectation.passed(), decision.passed(),
                    () -> "%s（%s）验收结论变化：%s / %s"
                            .formatted(expectation.file(), expectation.note(), decision.feedback(), decision.missingItems()));

            for (String fragment : expectation.missingContains()) {
                assertTrue(decision.missingItems() != null && decision.missingItems().contains(fragment),
                        () -> "%s 应报告缺失项「%s」，实际：%s"
                                .formatted(expectation.file(), fragment, decision.missingItems()));
            }
        }
    }

    /** 同一份报告连续验收多次，结论必须完全一致——这是「确定性验收」的最小验证。 */
    @Test
    void repeatedValidationIsStable() throws Exception {
        for (Expectation expectation : loadExpectations()) {
            ReviewDecision first = validator.validate(taskOf(readFixture(expectation.file())));
            for (int i = 0; i < 3; i++) {
                ReviewDecision again = validator.validate(taskOf(readFixture(expectation.file())));
                assertEquals(first, again, expectation.file() + " 第 " + (i + 2) + " 次验收结论漂移");
            }
        }
    }

    private List<Expectation> loadExpectations() throws Exception {
        try (InputStream in = resource("expected.json")) {
            return mapper.readValue(in, new TypeReference<List<Expectation>>() {
            });
        }
    }

    private String readFixture(String file) throws Exception {
        try (InputStream in = resource(file)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private InputStream resource(String name) {
        InputStream in = getClass().getClassLoader().getResourceAsStream("quality-golden/" + name);
        if (in == null) {
            throw new IllegalStateException("缺少黄金样本: quality-golden/" + name);
        }
        return in;
    }

    private ChenTask taskOf(String report) {
        ChenTask task = new ChenTask("golden", SCENE_MARKER);
        TaskStep step = new TaskStep("golden_step_1", 1, "质检执行", "");
        step.setOutput(report);
        step.setStatus(StepStatus.COMPLETED);
        task.getSteps().add(step);
        return task;
    }
}
