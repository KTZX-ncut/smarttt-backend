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
public class QuestionAIJudgeRequest {

    /** 问题列表 */
    private List<Map<String, Object>> questions;
    /** 学生作答列表 **/
    private List<Map<String, Object>> students;
}
