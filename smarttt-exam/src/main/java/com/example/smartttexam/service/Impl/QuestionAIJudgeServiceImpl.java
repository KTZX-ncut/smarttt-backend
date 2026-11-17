package com.example.smartttexam.service.Impl;

import com.example.smartttexam.Utils.CommonFunctions;
import com.example.smartttexam.Utils.PythonRunner;
import com.example.smartttexam.dto.*;
import com.example.smartttexam.mapper.CmKwadictMapper;
import com.example.smartttexam.mapper.TmTestquelibExtMapper;
import com.example.smartttexam.mapper.TmTestquelibKwaMapper;
import com.example.smartttexam.pojo.CmKwadict;
import com.example.smartttexam.pojo.TmTestquelib;
import com.example.smartttexam.pojo.TmTestquelibKwa;
import com.example.smartttexam.service.ProgressManager;
import com.example.smartttexam.service.QuestionAIJudgeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.File;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class QuestionAIJudgeServiceImpl implements QuestionAIJudgeService {

    @Autowired private CmKwadictMapper cmKwadictMapper;
    @Autowired private TmTestquelibExtMapper tmTestquelibExtMapper;
    @Autowired private TmTestquelibKwaMapper tmTestquelibKwaMapper;
    @Autowired private ProgressManager progressManager;

    @Value("${llm.api.url}") private String llmApiUrl;
    @Value("${llm.api.key}") private String llmApiKey;
    @Value("${llm.api.model:qwen3-235b}") private String llmModel;



    @Override
    public Result aiJudge(QuestionAIJudgeRequest request) {

        // 基本参数校验
        if (request == null) {
            return Result.error("判题参数不能为空");
        }

        if (request.getQuestions() == null || request.getQuestions().isEmpty()) {
            return Result.error("题目不能为空");
        }



        //生成任务ID
        String taskId = UUID.randomUUID()
                .toString()
                .substring(0, 8);

        try {
            // 构造传给Python的JSON
            Map<String, Object> judgeJson = new HashMap<>();

            judgeJson.put("questions", request.getQuestions());
            judgeJson.put("students", request.getStudents());

            // LLM配置
            judgeJson.put("apiKey", llmApiKey);
            judgeJson.put("apiUrl", llmApiUrl);
            judgeJson.put("model", llmModel);

            // 4. Java对象 -> JSON字符串
            ObjectMapper objectMapper = new ObjectMapper();

            String judgeJsonStr =
                    objectMapper.writeValueAsString(judgeJson);

            // 5. 调用Python
            PythonRunner.PythonResult pyResult =
                    PythonRunner.run(
                            "aiJudge.py",
                            judgeJsonStr,
                            taskId
                    );

            // 6. 判断Python是否执行成功
            if (!pyResult.isSuccess()) {
                return Result.error(
                        "AI判题失败: " + pyResult.getErrOutput()
                );
            }

            // 7. 找到Python生成的JSON结果
            File jsonFile = new File(
                    "smarttt-exam/src/main/resources/python/outputFiles/"
                            + taskId
                            + ".json"
            );

            if (!jsonFile.exists()) {
                return Result.error("AI判题结果文件未生成");
            }

            // 8. 读取Python判题结果
            List<Map<String, Object>> judgeResult;

            try {
                judgeResult = objectMapper.readValue(
                        jsonFile,
                        new com.fasterxml.jackson.core.type.TypeReference<
                                List<Map<String, Object>>>() {}
                );
            } catch (Exception e) {
                return Result.error(
                        "解析AI判题结果失败: " + e.getMessage()
                );
            }

            if (judgeResult == null || judgeResult.isEmpty()) {
                return Result.error("AI未返回有效判题结果");
            }

            // 9. 删除Python产生的临时结果文件
            if (!jsonFile.delete()) {
                System.out.println(
                        "警告：临时判题文件删除失败: "
                                + jsonFile.getAbsolutePath()
                );
            }

            // 10. 直接把AI判题结果返回给前端
            return Result.success(judgeResult);

        } catch (Exception e) {
            return Result.error(
                    "AI判题发生异常: " + e.getMessage()
            );
        }
    }


}
