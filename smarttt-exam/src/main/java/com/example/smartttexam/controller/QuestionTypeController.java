package com.example.smartttexam.controller;
import com.example.smartttexam.Utils.CommonFunctions;
import com.example.smartttexam.dto.*;
import com.example.smartttexam.service.QuestionTypeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import javax.servlet.http.HttpServletRequest;
import java.util.List;
@RestController
@RequestMapping("/exam/question-types")
public class QuestionTypeController {
    @Autowired private QuestionTypeService service;
    @ExceptionHandler(IllegalArgumentException.class)
    public Result invalid(IllegalArgumentException error) { return Result.error(error.getMessage()); }
    @GetMapping("/{type}")
    public Result list(@PathVariable String type,HttpServletRequest request) { return service.list(CommonFunctions.getToken(request),type); }
    @GetMapping("/{type}/privilege")
    public Result privilege(@PathVariable String type,HttpServletRequest request) { return service.privilege(CommonFunctions.getToken(request),type); }
    @PostMapping("/{type}")
    public Result save(@PathVariable String type,@RequestBody List<QuestionTypeSetting> settings,HttpServletRequest request) { return service.save(CommonFunctions.getToken(request),type,settings); }
}