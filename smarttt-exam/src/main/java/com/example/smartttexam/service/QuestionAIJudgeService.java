package com.example.smartttexam.service;

import com.example.smartttexam.dto.QuestionAIJudgeRequest;
import com.example.smartttexam.dto.QuestionGenRequest;
import com.example.smartttexam.dto.Result;

import java.util.List;

public interface QuestionAIJudgeService {
    Result aiJudge(QuestionAIJudgeRequest request);
}
