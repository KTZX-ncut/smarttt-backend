package com.example.smartttexam.service;
import com.example.smartttexam.dto.*;
import java.util.List;
public interface QuestionTypeService {
    Result list(Token token,String type);
    Result save(Token token,String type,List<QuestionTypeSetting> settings);
    Result privilege(Token token,String type);
}