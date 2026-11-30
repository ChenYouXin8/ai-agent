package io.github.chenyouxin8.chenaiagent.task;

import java.util.ArrayList;
import java.util.Comparator;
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

    public static final String SCENE_MARKER = "【工业铝型材表面质检任务】";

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
        TaskStep step = reportStep(task);
        String report = step == null || step.getOutput() == null ? "" : step.getOutput();

        if (report.isBlank()) {
            return fail("未产出质检报告", "缺少质检报告正文");
        }

        List<String> missing = new ArrayList<>();
        for (String keyword : CLASS_KEYWORDS) {
            if (!report.contains(keyword)) missing.add("缺少类别：" + keyword);
        }
        if (!report.contains("检出总数")) missing.add("缺少检出总数");
        if (!CONFIDENCE.matcher(report).find()) missing.add("缺少置信度数值");

        if (EMPTY_DETECTION.matcher(report).find()) {
            // 空检出必须由人工兜底：写「建议人工确认」，且结论不得出现「合格 / 放行」
            if (!MANUAL_REVIEW.matcher(report).find()) missing.add("空检出报告缺少「建议人工确认」结论");
            // 只在「处置结论」段落里查禁词：报告正文出现「未检出不代表合格或放行」这类
            // 免责说明是正确表述，整篇扫关键词会把合规报告判成违规
            String disposition = dispositionText(report);
            for (String word : FORBIDDEN_ON_EMPTY) {
                if (containsAffirmed(disposition, word)) missing.add("空检出报告不得出现「" + word + "」");
            }
        } else {
            boolean hasDisposition = DISPOSITIONS.stream().anyMatch(report::contains);
            if (!hasDisposition) missing.add("缺少处置结论（返工 / 报废）");
        }

        if (missing.isEmpty()) {
            return new ReviewDecision(true,
                    "质检报告通过字段校验（第 " + step.getSequence() + " 步）："
                            + CLASS_KEYWORDS.size() + " 类齐全、含总数与置信度、处置结论合规",
                    "");
        }
        return fail("质检报告未通过字段校验（第 " + step.getSequence() + " 步）", String.join("；", missing));
    }

    /**
     * 判断禁词是否被「肯定地」使用。
     *
     * <p>报告里常见的合规表述是「空检不代表合格」「全文无『合格』『放行』字样」，
     * 直接 contains 会把这些正确写法判成违规。规则：禁词前 6 个字符内出现否定词即视为否定语境。
     */
    private static boolean containsAffirmed(String text, String word) {
        int index = 0;
        while ((index = text.indexOf(word, index)) >= 0) {
            String before = text.substring(Math.max(0, index - 6), index);
            boolean negated = before.contains("不") || before.contains("非") || before.contains("无")
                    || before.contains("禁止") || before.contains("不得") || before.contains("勿")
                    || before.contains("未");
            if (!negated) return true;
            index += word.length();
        }
        return false;
    }

    /**
     * 截取「处置结论」段落：该行起，加上缩进的续写行，遇到空行或新的段落标记即停。
     *
     * <p>禁词检查必须限定在这一段：报告正文里写「未检出不代表合格或放行」是正确表述，
     * 而「处置结论：本批次合格」才是要拦的。没有该段落时退回全文检查，保守处理。
     */
    private static String dispositionText(String report) {
        String[] lines = report.split("\n", -1);
        int start = -1;
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].contains("处置结论")) {
                start = i;
                break;
            }
        }
        if (start < 0) return report;

        StringBuilder text = new StringBuilder(lines[start]).append('\n');
        for (int i = start + 1; i < lines.length && i <= start + 3; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty()) break;
            if (trimmed.startsWith("**") || trimmed.startsWith("#") || trimmed.startsWith("---")) break;
            // 顶格的新条目属于另一个论点（如「- 全文无合格字样」），不并入结论段落
            boolean indented = Character.isWhitespace(line.charAt(0));
            if (!indented && (trimmed.startsWith("-") || trimmed.startsWith("*") || trimmed.startsWith("|"))) break;
            text.append(line).append('\n');
        }
        return text.toString();
    }

    /**
     * 取「最终执行步」的报告正文，而不是固定读第 1 步。
     *
     * <p>执行步可能提前收尾（只回一句「任务已完成」），此时运行时会追加「补救与修正」步骤，
     * 真正的报告落在序号更高的步骤上。固定读第 1 步会让补救永远无效——报告已经修好，
     * 验收却仍然失败，任务被判 FAILED。
     *
     * <p>同时排除人工复核闸门（approvalStatus 非 NONE）：复核步只是复述结论，
     * 把它当报告来源会掩盖执行步的真实缺失，也可能让编造的数字蒙混过关。
     */
    private TaskStep reportStep(ChenTask task) {
        return task.getSteps().stream()
                .filter(step -> step.getApprovalStatus() == ApprovalStatus.NONE)
                .filter(step -> step.getOutput() != null && !step.getOutput().isBlank())
                .filter(step -> step.getSequence() == 1 || step.getOutput().contains("检出总数"))
                .max(Comparator.comparingInt(TaskStep::getSequence))
                .orElse(null);
    }

    private ReviewDecision fail(String feedback, String missingItems) {
        return new ReviewDecision(false, feedback, missingItems);
    }
}
