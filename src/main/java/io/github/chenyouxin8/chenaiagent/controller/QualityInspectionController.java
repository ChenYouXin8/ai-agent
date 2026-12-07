package io.github.chenyouxin8.chenaiagent.controller;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import io.github.chenyouxin8.chenaiagent.common.ApiResponse;
import io.github.chenyouxin8.chenaiagent.quality.QualityImageStore;
import io.github.chenyouxin8.chenaiagent.task.ApprovalStatus;
import io.github.chenyouxin8.chenaiagent.task.ArtifactAccessService;
import io.github.chenyouxin8.chenaiagent.task.ChenTask;
import io.github.chenyouxin8.chenaiagent.task.RequestIdentityService;
import io.github.chenyouxin8.chenaiagent.task.TaskManager;
import io.github.chenyouxin8.chenaiagent.task.TaskPriority;
import io.github.chenyouxin8.chenaiagent.task.TaskQuotaService;
import io.github.chenyouxin8.chenaiagent.task.TaskRuntimeService;
import io.github.chenyouxin8.chenaiagent.task.TaskScopeService;
import io.github.chenyouxin8.chenaiagent.task.TaskStep;
import io.github.chenyouxin8.chenaiagent.tools.DefectDetectionTool;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;
import java.time.Duration;

/**
 * 工业质检入口：把「一张图片」翻译成一次带固定约束的 Agent 任务。
 *
 * <p>不改动调度、审批、恢复等核心逻辑，只负责把质检流程写进任务提示词，
 * 其余能力（DAG 规划、并发、审批、断点恢复、死信、审计）全部复用原有实现。
 */
@RestController
@RequestMapping("/quality")
public class QualityInspectionController {

    private static final double DEFAULT_REVIEW_THRESHOLD = 0.60;

    private final TaskManager taskManager;
    private final TaskRuntimeService runtime;
    private final TaskScopeService scopeService;
    private final TaskQuotaService quotaService;
    private final RequestIdentityService identityService;
    private final QualityImageStore imageStore;
    private final DefectDetectionTool defectDetectionTool;
    private final ArtifactAccessService artifactAccessService;

    public QualityInspectionController(TaskManager taskManager,
                                       TaskRuntimeService runtime,
                                       TaskScopeService scopeService,
                                       TaskQuotaService quotaService,
                                       RequestIdentityService identityService,
                                       QualityImageStore imageStore,
                                       DefectDetectionTool defectDetectionTool,
                                       ArtifactAccessService artifactAccessService) {
        this.taskManager = taskManager;
        this.runtime = runtime;
        this.scopeService = scopeService;
        this.quotaService = quotaService;
        this.identityService = identityService;
        this.imageStore = imageStore;
        this.defectDetectionTool = defectDetectionTool;
        this.artifactAccessService = artifactAccessService;
    }

    /**
     * 上传待检图片。
     *
     * <p>检测服务只吃本机绝对路径，浏览器给不了路径，所以图片必须先落到服务端。
     * 返回的 imageId 同时用于「图片回显」「直连检测」「提交质检任务」三个入口，
     * 前端不需要接触任何服务器路径。
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<UploadView> upload(@RequestPart("file") MultipartFile file, HttpServletRequest httpRequest) {
        // 写盘入口必须与其它接口使用同一套身份校验：oauth2 校验已认证身份，
        // legacy 配置身份令牌后校验 X-Identity-Token，未配置时保持本机单用户兼容
        identityService.requireIdentity(httpRequest);
        try {
            QualityImageStore.StoredImage stored = imageStore.save(file);
            return ApiResponse.ok(new UploadView(
                    stored.imageId(),
                    stored.originalName(),
                    stored.size(),
                    "/quality/image/" + stored.imageId()));
        } catch (IllegalArgumentException e) {
            return ApiResponse.badRequest(e.getMessage());
        }
    }

    /** 回显已上传图片；只接受上传目录内的文件，避免路径穿越。 */
    @GetMapping("/image/{imageId}")
    public ResponseEntity<Resource> image(@PathVariable String imageId) {
        Path path;
        try {
            path = imageStore.resolve(imageId);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(imageStore.mediaType(path)))
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                .body(new FileSystemResource(path));
    }

    /**
     * 直连检测：跳过 LLM，直接拿到结构化检测结果，用于前端画框与快速验证模型。
     *
     * <p>与 Agent 链路共用同一个工具实现，保证「前端看到的框」与「报告里的数字」同源。
     */
    @PostMapping("/detect")
    public ApiResponse<JSONObject> detect(@RequestBody DetectRequest request, HttpServletRequest httpRequest) {
        identityService.requireIdentity(httpRequest);
        if (request == null) {
            return ApiResponse.badRequest("请求体不能为空");
        }
        String imagePath;
        try {
            imagePath = resolveImagePath(request.imageId(), request.imagePath());
        } catch (IllegalArgumentException e) {
            return ApiResponse.badRequest(e.getMessage());
        }
        if (imagePath == null) {
            return ApiResponse.badRequest("imageId 与 imagePath 至少提供一个");
        }
        String batchNo = request.batchNo() == null ? "" : request.batchNo().trim();
        return ApiResponse.ok(JSONUtil.parseObj(defectDetectionTool.detectDefects(imagePath, batchNo)));
    }

    @PostMapping("/inspect")
    public ApiResponse<ChenTask> inspect(@RequestBody InspectRequest request, HttpServletRequest httpRequest) {
        identityService.requireIdentity(httpRequest);
        if (request == null) {
            return ApiResponse.badRequest("请求体不能为空");
        }
        String imagePath;
        try {
            imagePath = resolveImagePath(request.imageId(), request.imagePath());
        } catch (IllegalArgumentException e) {
            return ApiResponse.badRequest(e.getMessage());
        }
        if (imagePath == null) {
            return ApiResponse.badRequest("imageId 与 imagePath 至少提供一个");
        }
        double threshold = request.reviewThreshold() != null
                && request.reviewThreshold() > 0 && request.reviewThreshold() < 1
                ? request.reviewThreshold() : DEFAULT_REVIEW_THRESHOLD;
        String batchNo = request.batchNo() == null || request.batchNo().isBlank()
                ? "BATCH-" + System.currentTimeMillis() : request.batchNo().trim();

        String tenantId = identityService.tenantId(httpRequest, request.tenantId());
        String userId = identityService.userId(httpRequest, request.userId());
        String sessionId = scopeService.normalize(request.sessionId(), "quality");
        quotaService.assertCanCreate(tenantId);

        ChenTask task = taskManager.create(
                buildPrompt(imagePath, batchNo, threshold),
                tenantId, userId, sessionId, TaskPriority.NORMAL);
        seedQualityPlan(task, imagePath, batchNo, threshold);
        runtime.start(task.getTaskId());
        return ApiResponse.ok(task);
    }

    /**
     * imageId 优先（前端上传场景），其次才是手工填写的路径（本机调试场景）。
     *
     * <p>手工路径不在上传目录内，必须落在产物允许根目录（chenmanus.artifacts.allowed-root，默认 ./data）
     * 下：绝对路径越界、{@code ../} 目录穿越、指向非普通文件一律拒绝，避免把服务器任意文件交给检测服务。
     */
    private String resolveImagePath(String imageId, String imagePath) {
        if (imageId != null && !imageId.isBlank()) {
            return imageStore.resolve(imageId.trim()).toString();
        }
        if (imagePath != null && !imagePath.isBlank()) {
            try {
                return artifactAccessService.resolveWithinRoot(imagePath.trim()).toString();
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("imagePath 必须位于允许的产物目录内：" + e.getMessage());
            }
        }
        return null;
    }

    /**
     * 质检场景预置固定 DAG：执行步 + 人工复核闸门。
     *
     * <p>为什么不交给 LLM 规划：质检流程是确定性的四段（检测 → 汇总 → 判定 → 报告），
     * 让 Planner 每次现编步骤既浪费一次模型调用，又会出现「步骤标题与内容不匹配」和
     * 「单步提前 doTerminate」两类失控。这里把计划固化，规划阶段直接跳过。
     */
    private void seedQualityPlan(ChenTask task, String imagePath, String batchNo, double threshold) {
        String execDescription = """
                本步骤只做一件事：完成对 %s 的本次检测与报告，不要拆分给其他步骤。
                1) 调用 detectDefects 工具，参数 imagePath="%s"，batchNo="%s"，不得自行构造检测结果。
                2) 用工具返回的 summary/defects 汇总六类缺陷：擦花、碰凹、起皮、漏底、脏点、裂纹。
                3) 输出完整 Markdown 质检报告（批次号、图片、检出总数、六类逐类数量与最高置信度（未检出写 0）、全局最高置信度、处置结论）。处置结论必须给出明确结论：检出总数 > 0 时必须二选一写「返工」或「报废」——任一类置信度低于阈值写「返工」并注明「需人工复核确认」，检出裂纹写「报废」；禁止用「建议人工复核」「待人工判定」代替处置结论（复核是流程动作，不是结论）。空检出写「未检出缺陷，建议人工抽样确认」。整份报告禁止出现「合格」「放行」。
                4) 报告中每个数字都必须来自工具返回，禁止估算、禁止四舍五入后改写。
                5) 不要调用 doTerminate 提前结束；报告正文就是本步骤的最终输出。
                """.formatted(batchNo, imagePath, batchNo);

        task.getSteps().add(new TaskStep(task.getTaskId() + "_step_1", 1,
                "质检执行：调用检测服务并生成报告", execDescription));

        String reviewDescription = """
                人工复核闸门：本步骤不重新检测，也不改写上一步的数字。审批已由人工完成，
                输出时须写明「人工复核：已批准」，再基于 Step 1 的检测结果与 %.2f 阈值给出最终处置：
                Step 1 有检出时写「返工 / 报废」，Step 1 为空检出时写「未检出缺陷，建议人工抽样确认」，
                禁止写「合格 / 放行」；并声明所有数字引用自 Step 1。
                不要调用 doTerminate 提前结束，复核结论本身就是本步骤的最终输出。
                """.formatted(threshold);

        task.getSteps().add(new TaskStep(task.getTaskId() + "_step_2", 2,
                "人工复核确认", reviewDescription, false, java.util.List.of(1),
                ApprovalStatus.PENDING));
        taskManager.save(task);
    }

    private String buildPrompt(String imagePath, String batchNo, double threshold) {
        return """
                【工业铝型材表面质检任务】
                批次号：%s
                待检图片本地路径：%s
                低置信度复核阈值：%.2f

                执行要求（必须严格遵守）：
                1. 先调用 detectDefects 工具对图片做检测，只传图片路径与批次号，不得自行构造检测结果。
                2. 把工具返回的 defects 按六类逐类汇总，六类必须全部出现在报告中：擦花（Scratches）、碰凹（Dents）、起皮（Peeling）、漏底（Bare_Metal）、脏点（Dirty_Marks）、裂纹（Cracks）。检出的写“数量 + 该类最高置信度”，未检出的也必须写明“0 个，最高置信度 0.00”。
                3. 若 status 为 ok 且 defects 为空：报告必须写“检出总数 0，未检出缺陷，建议人工抽样确认”。这是正常结果，不要重试、不要猜测、不要补写缺陷；但严禁把空检写成“合格”“放行”——本场景漏检代价远高于误报，未检出只代表模型没看到，必须由人工兜底。
                4. 若 status 为 error，停止后续判定，在报告中写明失败原因（reason 与 detail），不得编造任何检测数据。
                5. 若检出 Cracks（裂纹），或任一类最高置信度低于 %.2f，必须把“人工复核”步骤标记为需要人工审批。
                6. 最终输出 Markdown 质检报告，包含：批次号、图片、检出总数、六类逐类明细、全局最高置信度、处置结论。处置结论分两种：有检出时必须在「返工」与「报废」中二选一给出明确结论，并引用具体类别与置信度、与阈值 %.2f 做比较；不得以「建议人工复核」代替处置结论（复核是流程动作，不是结论）。空检出时只能写“未检出缺陷，建议人工抽样确认”。整份报告禁止出现“合格”“放行”字样。报告中的所有数字必须直接来自工具返回结果，禁止估算或四舍五入后再叙述。
                """.formatted(batchNo, imagePath, threshold, threshold, threshold);
    }

    public record UploadView(String imageId, String imageName, long size, String imageUrl) {
    }

    public record DetectRequest(String imageId, String imagePath, String batchNo) {
    }

    public record InspectRequest(String imageId, String imagePath, String batchNo, String tenantId,
                                 String userId, String sessionId, Double reviewThreshold) {
    }
}
