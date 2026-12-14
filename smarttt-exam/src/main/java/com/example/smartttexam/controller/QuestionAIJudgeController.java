package com.example.smartttexam.controller;

import com.example.smartttexam.Utils.AuthRequired;
import com.example.smartttexam.Utils.CommonFunctions;
import com.example.smartttexam.service.AiSimulationService;
import com.example.smartttexam.dto.QuestionAIJudgeRequest;
import com.example.smartttexam.dto.QuestionGenRequest;
import com.example.smartttexam.dto.Result;
import com.example.smartttexam.dto.Token;
import com.example.smartttexam.mapper.CmClassroomMapper;
import com.example.smartttexam.service.QuestionGenService;
import io.swagger.annotations.Api;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import java.util.List;

@Api(tags = "AI判题")
@RestController
@RequestMapping("/exam/question")
public class QuestionAIJudgeController {

    @Autowired
    /** 统一处理 AI 模拟试卷相关操作。 */
    private AiSimulationService simulationService;

    @Autowired
    private CmClassroomMapper classroomMapper;

    private String resolveCourseId(HttpServletRequest request) {
        Token token = CommonFunctions.getToken(request);
        if (token == null || token.getObsid() == null) return "";
        String obsid = token.getObsid();
        if (classroomMapper.isCourse(obsid) > 0) return obsid;
        String cid = classroomMapper.getCourseIdByClassroomId(obsid);
        if (cid != null) return cid;
        return obsid;
    }


    @PostMapping("/aiJudge")
    @AuthRequired(type = "admin", menu = "", isReadOnly = false)
    public Result aiJudge(HttpServletRequest httpRequest,
                                     @RequestBody QuestionAIJudgeRequest request) {

        return simulationService.gradeStudentAnswers(request);
    }


}
