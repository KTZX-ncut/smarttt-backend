package com.example.smartttexam.pojo;

import lombok.Data;

/** 一批 AI 出题、学生作答和评分对应一张模拟试卷。 */
@Data
public class AiSimulationPaper {
    private String id;
    private String name;
    private String classroomId;
    private String status;
    private String studentIdsJson;
    private Integer questionCount;
    private Integer studentCount;
}
