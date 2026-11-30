package io.github.chenyouxin8.chenaiagent.task;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 质检场景的确定性验收器。
 *
 * <p>LLM Reviewer 对「质检报告是否合格」的判断标准会随每次调用漂移，
 * 同一份报告可能这次通过、下次被要求补新字段。工业质检的验收标准本身是确定的
 * （六类齐全、有总数、有置信度、有处置建议），因此这里改用规则校验，
 * 保证同一份报告得到同一个验收结论。
 */
public class QualityReportValidator {

    static final String SCENE_MARKER = "【工业铝型材表面质检任务】";

    private static final List<String> CLASS_KEYWORDS =
            List.of("擦花", "碰凹", "起皮", "漏底", "脏点", "裂纹");
    private static final Pattern CONFIDENCE = Pattern.compile("0\\.\\d{2,4}");
    private static final List<String> DISPOSITIONS = List.of("返工", "报废", "人工确认");
    private static final List<String> FORBIDDEN_ON_EMPTY = List.of("合格", "放行");
    /** 命中即认为报告声明了「零检出」，例如「检出总数**: 0」「检出总数 0」。 */
    private static final Pattern EMPTY_DETECTION = Pattern.compile("检出总数[^0-9]{0,8}0(?![0-9])");
    /** 空检出的人工兜底结论，容许「人工抽样确认」「建议人工复核确认」等写法。 */
    private static final Pattern MANUAL_REVIEW = Pattern.compile("人工[^\\n。；]{0,12}确认");

    public boolean supports(ChenTask task) {
        return task != null && task.getPrompt() != null && task.getPrompt().contains(SCENE_MARKER);
    }

    public ReviewDecision validate(ChenTask task) {
        String report = task.getSteps().stream()
                .filter(step -> step.getSequence() == 1)
                .filter(step -> step.getOutput() != null && !step.getOutput().isBlank())
                .map(TaskStep::getOutput)
                .findFirst()
                .orElse("");

        if (report.isBlank()) {
            return fail("第一步未产出质检报告", "缺少质检报告正文");
        }

        List<String> missing = new ArrayList<>();
        for (String keyword : CLASS_KEYWORDS) {
            if (!report.contains(keyword)) missing.add("缺少类别：" + keyword);
        }
        if (!report.contains("检出总数")) missing.add("缺少检出总数");
        if (!CONFIDENCE.matcher(report).find()) missing.add("缺少置信度数值");

        if (EMPTY_DETECTION.matcher(report).find()) {
            // 空检出必须由人工兜底：写「建议人工确认」，且不得出现「合格 / 放行」
            if (!MANUAL_REVIEW.matcher(report).find()) missing.add("空检出报告缺少「建议人工确认」结论");
            for (String word : FORBIDDEN_ON_EMPTY) {
                if (report.contains(word)) missing.add("空检出报告不得出现「" + word + "」");
            }
        } else {
            boolean hasDisposition = DISPOSITIONS.stream().anyMatch(report::contains);
            if (!hasDisposition) missing.add("缺少处置结论（返工 / 报废）");
        }

        if (missing.isEmpty()) {
            return new ReviewDecision(true,
                    "质检报告通过字段校验：" + CLASS_KEYWORDS.size() + " 类齐全、含总数与置信度、处置结论合规",
                    "");
        }
        return fail("质检报告未通过字段校验", String.join("；", missing));
    }

    private ReviewDecision fail(String feedback, String missingItems) {
        return new ReviewDecision(false, feedback, missingItems);
    }
}
