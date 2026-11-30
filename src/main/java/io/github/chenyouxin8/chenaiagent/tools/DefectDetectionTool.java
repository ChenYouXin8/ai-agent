package io.github.chenyouxin8.chenaiagent.tools;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * 工业质检工具：把外部 YOLOv11n 缺陷检测服务包装成 Agent 可调用的工具。
 *
 * <p>与检测服务约定的三态返回：
 * <ul>
 *   <li>status=ok 且 defects 非空：检出缺陷</li>
 *   <li>status=ok 且 defects 为空：未检出缺陷，属于正常结果，不应重试</li>
 *   <li>status=error：服务不可用 / 图片不可读 / 推理失败，需在报告中如实说明</li>
 * </ul>
 *
 * <p>工具本身不做任何判定，判定与汇总交给上层 Agent，保证失败可定位。
 */
@Component
public class DefectDetectionTool {

    private static final int READ_TIMEOUT_MS = 20_000;

    private final String predictUrl;

    public DefectDetectionTool(
            @Value("${chenmanus.defect.service-url:http://127.0.0.1:8010}") String serviceUrl) {
        String base = serviceUrl == null ? "" : serviceUrl.trim();
        if (base.isBlank()) base = "http://127.0.0.1:8010";
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        this.predictUrl = base + "/predict";
    }

    @Tool(description = "对工业铝型材表面图片执行缺陷检测（YOLOv11n），六类缺陷：擦花、碰凹、起皮、漏底、脏点、裂纹。返回结构化 JSON：status、检出类别、置信度、包围盒与耗时。只接受本地图片绝对路径。")
    public String detectDefects(
            @ToolParam(description = "待检图片的本地绝对路径，例如 D:/projectt/Aluminum_Defect_YOLOv11/data/dataset_v5/images/val/sample.jpg") String imagePath,
            @ToolParam(description = "批次号，用于报告归档，可为空字符串") String batchNo) {
        if (imagePath == null || imagePath.isBlank()) {
            return error("bad_request", "image_path 不能为空");
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("image_path", imagePath.trim());
        payload.put("batch_no", batchNo == null ? "" : batchNo.trim());
        try {
            HttpResponse response = HttpRequest.post(predictUrl)
                    .timeout(READ_TIMEOUT_MS)
                    .body(JSONUtil.toJsonStr(payload), "application/json")
                    .execute();
            String body = response.body();
            if (body == null || body.isBlank()) {
                return error("service_error", "检测服务返回空响应，HTTP " + response.getStatus());
            }
            if (!response.isOk()) {
                return error("service_error", "检测服务返回 HTTP " + response.getStatus());
            }
            // 原样透传检测服务的三态结果：空检出也是合法结果，由 Agent 判定为未检出缺陷
            JSONObject json = JSONUtil.parseObj(body);
            return json.toString();
        } catch (Exception e) {
            return error("service_unavailable",
                    "无法连接检测服务 " + predictUrl + "："
                            + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private String error(String reason, String detail) {
        JSONObject json = JSONUtil.createObj();
        json.set("status", "error");
        json.set("reason", reason);
        json.set("detail", detail);
        json.set("hint", "请确认缺陷检测服务已启动（默认 http://127.0.0.1:8010），且图片路径可被该服务读取");
        return json.toString();
    }
}
