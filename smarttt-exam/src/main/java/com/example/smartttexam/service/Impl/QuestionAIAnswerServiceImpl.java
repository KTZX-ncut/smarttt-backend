package com.example.smartttexam.service.Impl;

import com.example.smartttexam.Utils.PythonRunner;
import com.example.smartttexam.dto.QuestionAIAnswerRequest;
import com.example.smartttexam.dto.Result;
import com.example.smartttexam.service.QuestionAIAnswerService;
import com.example.smartttexam.mapper.CmClassroomStudentMapper;
import com.example.smartttexam.pojo.CmClassroomStudent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.util.*;
import java.util.UUID;


@Service
public class QuestionAIAnswerServiceImpl implements QuestionAIAnswerService {
    @Autowired
    private CmClassroomStudentMapper classroomStudentMapper;
    @Autowired
    private StudentKwaHistoryService historyService;

    /**
     * 根据教学课堂 ID 获取学生名单，按课堂学生序号排序。
     */
    @Override
    public List<CmClassroomStudent> getStudentsByClassroomId(String classroomId) {
        if (classroomId == null || classroomId.trim().isEmpty()) {
            throw new IllegalArgumentException("课堂ID不能为空");
        }
        return classroomStudentMapper.getStudentsByClassroomId(classroomId);
    }


    @Value("${llm.api.url}")
    private String llmApiUrl;


    @Value("${llm.api.key}")
    private String llmApiKey;


    @Value("${llm.api.model:qwen3-235b}")
    private String llmModel;



    @Override
    public Result aiAnswer(QuestionAIAnswerRequest request) {

        // 参数校验
        if(request == null){

            return Result.error("生成答案参数不能为空");

        }


        if(request.getQuestions()==null ||
                request.getQuestions().isEmpty()){

            return Result.error("题目不能为空");

        }



        if (request.getStudents() == null || request.getStudents().isEmpty()) {
            return Result.error("作答学生不能为空");
        }

        String taskId =
                UUID.randomUUID()
                        .toString()
                        .substring(0,8);



        try{


            /*
             * 构造发送给Python的数据
             */
            Map<String,Object> answerJson =
                    new HashMap<>();


            answerJson.put(
                    "questions",
                    request.getQuestions()
            );

            answerJson.put("students", historyService.buildStudents(request));

            // LLM配置
            answerJson.put(
                    "apiKey",
                    llmApiKey
            );


            answerJson.put(
                    "apiUrl",
                    llmApiUrl
            );


            answerJson.put(
                    "model",
                    llmModel
            );



            ObjectMapper mapper =
                    new ObjectMapper();


            String json =
                    mapper.writeValueAsString(answerJson);



            /*
             * 调用Python生成答案
             */
            PythonRunner.PythonResult pyResult =
                    PythonRunner.run(
                            "aiAnswer.py",
                            json,
                            taskId
                    );



            if(!pyResult.isSuccess()){

                return Result.error(
                        "AI生成答案失败:"
                                + pyResult.getErrOutput()
                );

            }



            /*
             * 读取Python结果
             */
            File jsonFile =
                    new File(
                            "smarttt-exam/src/main/resources/python/outputFiles/"
                                    + taskId
                                    + ".json"
                    );



            if(!jsonFile.exists()){

                return Result.error(
                        "AI生成答案文件未生成"
                );

            }



            List<Map<String,Object>> answerResult;


            try{


                answerResult =
                        mapper.readValue(
                                jsonFile,
                                new com.fasterxml.jackson.core.type.TypeReference<
                                        List<Map<String,Object>>>(){}
                        );


            }catch(Exception e){


                return Result.error(
                        "解析AI答案失败:"
                                + e.getMessage()
                );

            }



            if(answerResult==null ||
                    answerResult.isEmpty()){

                return Result.error(
                        "AI未生成有效答案"
                );

            }



            // 删除临时文件
            if(false && !jsonFile.delete()){

                System.out.println(
                        "临时文件删除失败:"
                                + jsonFile.getAbsolutePath()
                );

            }



            return Result.success(answerResult);



        }catch(Exception e){


            return Result.error(
                    "AI生成答案异常:"
                            + e.getMessage()
            );

        }


    }


}