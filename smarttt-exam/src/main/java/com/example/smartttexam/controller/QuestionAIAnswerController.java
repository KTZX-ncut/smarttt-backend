package com.example.smartttexam.controller;

import com.example.smartttexam.Utils.AuthRequired;
import com.example.smartttexam.Utils.CommonFunctions;
import com.example.smartttexam.dto.QuestionAIAnswerRequest;
import com.example.smartttexam.dto.QuestionAIJudgeRequest;
import com.example.smartttexam.dto.Result;
import com.example.smartttexam.dto.Token;
import com.example.smartttexam.mapper.CmClassroomMapper;
import com.example.smartttexam.service.QuestionAIAnswerService;
import com.example.smartttexam.service.QuestionAIJudgeService;
import io.swagger.annotations.Api;
import lombok.extern.slf4j.Slf4j;
import com.example.smartttexam.pojo.CmClassroomStudent;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;

@Slf4j
@Api(tags = "AI答题")
@RestController
@RequestMapping("/exam/question")
public class QuestionAIAnswerController {

    @Autowired
    private QuestionAIAnswerService questionAIAnswerService;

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


    /** 查询当前 Token 所选课堂的学生名单。 */
    @GetMapping("/students")
    public Result getClassroomStudents(HttpServletRequest httpRequest) {
        Token token = CommonFunctions.getToken(httpRequest);
        if (token == null || token.getObsid() == null || token.getObsid().trim().isEmpty()) {
            return Result.error("当前Token未包含课堂信息，请先选择课堂");
        }

        String classroomId = token.getObsid();
        if (classroomMapper.isCourse(classroomId) > 0) {
            return Result.error("当前选择的是课程，请先切换到具体课堂");
        }
        if (classroomMapper.getCourseIdByClassroomId(classroomId) == null) {
            return Result.error("当前Token对应的课堂不存在，请重新选择课堂");
        }

        List<CmClassroomStudent> students = questionAIAnswerService.getStudentsByClassroomId(classroomId);
        log.info("模拟作答学生名单查询：classroomId={}, studentCount={}", classroomId, students.size());
        return Result.success(students);
    }
    @PostMapping("/aiAnswer")
    @AuthRequired(type = "admin", menu = "", isReadOnly = false)
    public Result aiJudge(HttpServletRequest httpRequest,
                                     @RequestBody QuestionAIAnswerRequest request) {

        Token token = CommonFunctions.getToken(httpRequest);
        if (token == null || token.getObsid() == null) return Result.error("请先登录并选择课堂");
        request.setClassroomId(token.getObsid());
        return questionAIAnswerService.aiAnswer(request);
    }


}
