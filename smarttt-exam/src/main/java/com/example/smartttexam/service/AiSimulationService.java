package com.example.smartttexam.service;

import com.example.smartttexam.dto.*;

public interface AiSimulationService {
    Result list(Token token, int page, int size, String keyword, String status);
    Result create(Token token, AiSimulationCreateRequest request);
    Result saveQuestions(Token token, String id, AiSimulationQuestionRequest request);
    Result delete(Token token, String id);
    Result detail(Token token, String id);
    Result execute(Token token, String id, String action);
}
