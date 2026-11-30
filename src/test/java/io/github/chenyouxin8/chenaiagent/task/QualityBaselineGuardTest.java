package io.github.chenyouxin8.chenaiagent.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 评测基线守卫：仓库里最新的 baseline.json 不得低于已达成的水准。
 *
 * <p>为什么需要它：批量评测要真实调用模型，CI 里跑不了（没有 GPU、没有 Key、没有外网额度）。
 * 但「评测结果变差却没人发现」是更危险的问题——有人改了提示词、换了模型、动了验收规则，
 * 只要重新生成 baseline 并提交，历史指标就被悄悄覆盖。
 *
 * <p>这里的做法是把基线当成契约：数字一致性必须 100%，完成率与验收通过率不得低于阈值。
 * 想让 CI 通过，只能让新一版评测真的达到这个水准，或者显式下调阈值并说明原因。
 *
 * <p>基线生成方式：`python scripts/quality-batch-eval.py --per-class 3 --empty 2`
 */
class QualityBaselineGuardTest {

    /** 数字一致性没有折扣空间：报告里的数字必须逐项等于工具返回。 */
    private static final double MIN_CONSISTENCY_RATE = 1.0;
    /** 任务完成率与验收通过率允许少量波动（模型输出存在抖动）。 */
    private static final double MIN_COMPLETED_RATE = 0.90;
    private static final double MIN_REVIEW_PASS_RATE = 0.90;
    /** 单条任务 P95 耗时上限（毫秒），超过说明链路或模型出现退化。 */
    private static final long MAX_P95_MS = 90_000;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void latestBaselineMeetsQualityBar() throws Exception {
        Path baseline = latestBaseline();
        Assumptions.assumeTrue(baseline != null, "未找到 evaluation/quality-batch/*/baseline.json，跳过基线守卫");

        JsonNode summary = mapper.readTree(baseline.toFile()).path("summary");
        int cases = summary.path("cases").asInt();
        assertTrue(cases >= 10, "基线用例数过少（" + cases + "），不足以支撑 P95 口径：" + baseline);

        assertEquals(MIN_CONSISTENCY_RATE, summary.path("consistencyRate").asDouble(), 1e-9,
                "报告数字与工具返回不一致的用例存在，基线：" + baseline);
        assertTrue(summary.path("completedRate").asDouble() >= MIN_COMPLETED_RATE,
                "任务完成率低于阈值：" + summary.path("completedRate").asDouble() + " / " + baseline);
        assertTrue(summary.path("reviewPassRate").asDouble() >= MIN_REVIEW_PASS_RATE,
                "验收通过率低于阈值：" + summary.path("reviewPassRate").asDouble() + " / " + baseline);
        assertTrue(summary.path("durationP95Ms").asLong() <= MAX_P95_MS,
                "P95 耗时超出上限：" + summary.path("durationP95Ms").asLong() + "ms / " + baseline);
    }

    /** 取时间戳命名最新的一份基线。 */
    private Path latestBaseline() throws Exception {
        Path root = Path.of("evaluation", "quality-batch");
        if (!Files.isDirectory(root)) {
            return null;
        }
        try (Stream<Path> dirs = Files.list(root)) {
            List<Path> candidates = dirs
                    .map(dir -> dir.resolve("baseline.json"))
                    .filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(path -> path.getParent().getFileName().toString()))
                    .toList();
            return candidates.isEmpty() ? null : candidates.get(candidates.size() - 1);
        }
    }
}
