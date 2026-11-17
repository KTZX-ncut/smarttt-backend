package com.example.smartttexam.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * AI出题请求
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class QuestionAIAnswerRequest {

    /** 由后端从当前 Token 或模拟试卷确定，不信任前端传入值。 */
    private String classroomId;

    /** 问题列表 */
    private List<Map<String, Object>> questions;
    /** 学生列表 **/
    private List<Map<String, Object>> students;
}
