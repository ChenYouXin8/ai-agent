package io.github.chenyouxin8.chenaiagent.task;

import org.springframework.stereotype.Service;

@Service
public class AgentRolePromptService {

    public AgentRole resolve(String type, String title) {
        String value = ((type == null ? "" : type) + " " + (title == null ? "" : title)).toUpperCase();
        // 质检优先：检测/判定类步骤必须先命中 Inspector，避免被通用的 REPORT/ANALYSIS 抢走角色
        if (value.contains("INSPECT") || value.contains("QUALITY") || value.contains("DETECT")
                || value.contains("DEFECT") || value.contains("质检") || value.contains("检测")) return AgentRole.INSPECTOR;
        if (value.contains("RESEARCH") || value.contains("WEB") || value.contains("SEARCH")) return AgentRole.RESEARCHER;
        if (value.contains("CODE") || value.contains("PROGRAM") || value.contains("JAVA") || value.contains("VUE")) return AgentRole.CODER;
        if (value.contains("DOCUMENT") || value.contains("WRITE") || value.contains("REPORT")) return AgentRole.WRITER;
        if (value.contains("ANALYSIS") || value.contains("ANALY") || value.contains("REVIEW")) return AgentRole.ANALYST;
        return AgentRole.GENERAL;
    }

    public String instruction(AgentRole role) {
        return switch (role) {
            case RESEARCHER -> "角色：Researcher。重点是获取可靠资料、交叉核验来源、提取事实，不要凭空推断。";
            case ANALYST -> "角色：Analyst。重点是比较、推理、识别关键约束和证据，并明确结论依据。";
            case CODER -> "角色：Coder。重点是检查现有代码、实际修改文件、运行可用测试，并报告具体变更。";
            case WRITER -> "角色：Writer。重点是把已验证的信息组织成清晰、可交付的文档或报告。";
            case INSPECTOR -> "角色：Inspector。依据 defect_detection 工具返回的结构化结果做判定：数量、类别与置信度必须直接引用工具输出，禁止推断或估算；工具返回 error 时如实说明失败原因，不得编造检测数据；检出为空应判定为未检出缺陷，不要重试。";
            case GENERAL -> "角色：General Agent。使用最合适的工具完成当前步骤。";
        };
    }
}
