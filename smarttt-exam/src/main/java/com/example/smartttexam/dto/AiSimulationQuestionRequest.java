package com.example.smartttexam.dto;

import lombok.Data;
import java.util.List;

@Data
public class AiSimulationQuestionRequest {
    private List<Question> questions;
    private List<String> studentIds;

    @Data
    public static class Question {
        private String id;
        private Integer type;
        private Integer fullScore;
        private List<String> selectedKwaIds;
        private String question;
        private String standardAnswer;
        private String scoringRubric;
        private boolean locked;
    }
}
