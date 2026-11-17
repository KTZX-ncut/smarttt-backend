package com.example.smartttexam.service;

import com.example.smartttexam.dto.QuestionAIAnswerRequest;
import com.example.smartttexam.dto.QuestionAIJudgeRequest;
import com.example.smartttexam.dto.Result;

import com.example.smartttexam.pojo.CmClassroomStudent;
import java.util.List;

public interface QuestionAIAnswerService {
    /** 根据教学课堂 ID 获取学生名单。 */
    List<CmClassroomStudent> getStudentsByClassroomId(String classroomId);

    Result aiAnswer(QuestionAIAnswerRequest request);
}
