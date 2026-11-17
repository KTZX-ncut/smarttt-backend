package com.example.smartttexam.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * AI出题请求
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class QuestionGenTestRequest {

    private String courseId;
    private String classroomId;

    // 旧字段暂时保留，避免尚未修改的Service编译报错
    private List<String> selectedKwaIds;

    private Integer objectiveQuestionCount;
    private Integer subjectiveQuestionCount;

    private String unitId;
    private String creatorId;
    private String creator;

    /** 题目总数 */
    private Integer questionCount;

    /** 每道题的配置列表 */
    private List<QuestionConfig> questionConfigs;

    /**
     * 一道题的配置信息
     */
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class QuestionConfig {

        /** 题目编号，例如01、02 */
        private String questionId;

        /** 题型：1单选、2多选、3判断、4填空、5简答 */
        private Integer type;

        /** 这道题选择的多个KWA */
        private List<String> selectedKwaIds;

        /** 可选满分；旧页面未指定时沿用自动分值。 */
        private Integer fullScore;

        public QuestionConfig(String questionId, Integer type, List<String> selectedKwaIds, String kwaCoveragePolicy) {
            this(questionId, type, selectedKwaIds, null, kwaCoveragePolicy);
        }

        /** 接收当前前端发送的覆盖规则 */
        private String kwaCoveragePolicy;
    }
}