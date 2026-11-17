package com.example.smartttexam.service;

import com.example.smartttexam.dto.QuestionGenRequest;
import com.example.smartttexam.dto.QuestionGenTestRequest;
import com.example.smartttexam.dto.Result;

import java.util.List;

public interface QuestionGenTestService {
    Result getCourseKwa(String courseId);
    Result questionGenTest(QuestionGenTestRequest request);
}
