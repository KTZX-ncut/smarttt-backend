package com.example.smartttexam.service.Impl;

import com.example.smartttexam.Utils.PythonRunner;
import com.example.smartttexam.dto.*;
import com.example.smartttexam.mapper.CmKwadictMapper;
import com.example.smartttexam.pojo.CmKwadict;
import com.example.smartttexam.service.QuestionGenTestService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.util.*;

@Service
public class QuestionGenTestServiceImpl implements QuestionGenTestService {

    @Autowired
    private CmKwadictMapper cmKwadictMapper;

    @Value("${llm.api.url}")
    private String llmApiUrl;

    @Value("${llm.api.key}")
    private String llmApiKey;

    @Value("${llm.api.model:qwen3-235b}")
    private String llmModel;

    @Override
    public Result getCourseKwa(String courseId) {
        List<CmKwadict> kwaList =
                cmKwadictMapper.getKwaByCourseId(courseId);

        List<KwaContextDTO> result = new ArrayList<>();

        for (CmKwadict k : kwaList) {
            result.add(new KwaContextDTO(
                    k.getKeywordid(),
                    k.getKeywordName(),
                    k.getAbilityid(),
                    k.getAbilityName(),
                    k.getId(),
                    k.getName()
            ));
        }

        return Result.success(result);
    }

    @Override
    public Result questionGenTest(QuestionGenTestRequest request) {

        // 1. 校验请求
        if (request == null) {
            return Result.error("生成题目参数不能为空");
        }

        List<QuestionGenTestRequest.QuestionConfig> configs =
                request.getQuestionConfigs();

        if (configs == null || configs.isEmpty()) {
            return Result.error("题目配置不能为空");
        }

        Set<String> questionIds = new HashSet<>();

        int objectiveCount = 0;
        int subjectiveCount = 0;

        for (int i = 0; i < configs.size(); i++) {
            QuestionGenTestRequest.QuestionConfig config =
                    configs.get(i);

            String prefix = "第" + (i + 1) + "题";

            if (config == null) {
                return Result.error(prefix + "配置不能为空");
            }

            if (config.getQuestionId() == null
                    || config.getQuestionId().trim().isEmpty()) {
                return Result.error(prefix + "编号不能为空");
            }

            if (!questionIds.add(config.getQuestionId())) {
                return Result.error("题目编号不能重复");
            }

            Integer type = config.getType();

            if (type == null || type < 1 || type > 5) {
                return Result.error(prefix + "题型必须为1至5");
            }

            if(config.getFullScore()!=null && (config.getFullScore()<1 || config.getFullScore()>100)) {
                return Result.error(prefix + "满分必须为1至100的整数");
            }
            List<String> selectedIds = config.getSelectedKwaIds();

            if (selectedIds == null || selectedIds.isEmpty()) {
                return Result.error(prefix + "至少选择一个KWA");
            }

            for (String kwaId : selectedIds) {
                if (kwaId == null || kwaId.trim().isEmpty()) {
                    return Result.error(prefix + "存在无效的KWA ID");
                }
            }

            if (type == 5) {
                subjectiveCount++;
            } else {
                objectiveCount++;
            }
        }

        // 根据逐题配置核对主客观题数量
        if (request.getObjectiveQuestionCount() == null
                || request.getSubjectiveQuestionCount() == null) {
            return Result.error("主客观题数量不能为空");
        }

        if (request.getObjectiveQuestionCount() != objectiveCount
                || request.getSubjectiveQuestionCount() != subjectiveCount) {
            return Result.error("主客观题数量与逐题配置不一致");
        }

        if (request.getQuestionCount() != null
                && request.getQuestionCount() != configs.size()) {
            return Result.error("题目总数与逐题配置不一致");
        }

        // 2. 生成唯一任务ID
        String taskId = UUID.randomUUID()
                .toString()
                .replace("-", "");

        // 与Python脚本的输出位置保持一致
        File jsonFile = new File(
                "smarttt-exam/src/main/resources/python/outputFiles/"
                        + taskId
                        + ".json"
        );

        try {
            // 3. 为每道题分别查询KWA并构造配置
            Map<String, Object> genJson = new HashMap<>();

            List<Map<String, Object>> questionConfigList =
                    new ArrayList<>();

            for (QuestionGenTestRequest.QuestionConfig config : configs) {

                // 去重，保留用户选择顺序
                List<String> selectedIds = new ArrayList<>(
                        new LinkedHashSet<>(config.getSelectedKwaIds())
                );

                List<CmKwadict> kwaList =
                        cmKwadictMapper.getKwaByIds(selectedIds);

                if (kwaList == null || kwaList.isEmpty()) {
                    return Result.error(
                            "题目" + config.getQuestionId()
                                    + "未查询到有效KWA"
                    );
                }

                // 通过ID匹配查询结果
                Map<String, CmKwadict> kwaById = new HashMap<>();

                for (CmKwadict k : kwaList) {
                    if (k != null && k.getId() != null) {
                        kwaById.put(String.valueOf(k.getId()), k);
                    }
                }

                List<Map<String, String>> kwaMapList =
                        new ArrayList<>();

                for (String kwaId : selectedIds) {
                    CmKwadict k = kwaById.get(kwaId);

                    if (k == null) {
                        return Result.error(
                                "题目" + config.getQuestionId()
                                        + "选择的KWA不存在：" + kwaId
                        );
                    }

                    Map<String, String> item = new LinkedHashMap<>();

                    item.put("kwaId", kwaId);

                    item.put(
                            "keyword",
                            k.getKeywordName() != null
                                    ? k.getKeywordName() : ""
                    );

                    item.put(
                            "ability",
                            k.getAbilityName() != null
                                    ? k.getAbilityName() : ""
                    );

                    item.put(
                            "kwaName",
                            k.getName() != null
                                    ? k.getName() : ""
                    );

                    kwaMapList.add(item);
                }

                Map<String, Object> questionConfig =
                        new LinkedHashMap<>();

                questionConfig.put(
                        "questionId",
                        config.getQuestionId()
                );

                questionConfig.put(
                        "type",
                        config.getType()
                );

                questionConfig.put(
                        "selectedKwaIds",
                        selectedIds
                );

                questionConfig.put(
                        "kwaList",
                        kwaMapList
                );

                // 当前固定要求同一道题覆盖全部所选KWA
                questionConfig.put(
                        "kwaCoveragePolicy",
                        "REQUIRE_ALL_IN_ONE_QUESTION"
                );

                if(config.getFullScore()!=null) questionConfig.put("fullScore",config.getFullScore());
                questionConfigList.add(questionConfig);
            }

            genJson.put("questionConfigs", questionConfigList);
            genJson.put("questionCount", configs.size());
            genJson.put("objectiveQuestionCount", objectiveCount);
            genJson.put("subjectiveQuestionCount", subjectiveCount);

            // LLM配置
            genJson.put("apiKey", llmApiKey);
            genJson.put("apiUrl", llmApiUrl);
            genJson.put("model", llmModel);

            // 4. Java对象转为JSON字符串
            ObjectMapper objectMapper = new ObjectMapper();

            String genJsonStr =
                    objectMapper.writeValueAsString(genJson);

            // 5. 调用Python
            PythonRunner.PythonResult pyResult =
                    PythonRunner.run(
                            "generateQuestionTest.py",
                            genJsonStr,
                            taskId
                    );

            if (!pyResult.isSuccess()) {
                return Result.error(
                        "AI生成题目失败: " + pyResult.getErrOutput()
                );
            }

            // 6. 检查输出文件
            if (!jsonFile.isFile()) {
                return Result.error("AI生成题目结果文件未生成");
            }

            // 7. 读取逐题结果
            List<Map<String, Object>> results;

            try {
                results = objectMapper.readValue(
                        jsonFile,
                        new TypeReference<List<Map<String, Object>>>() {}
                );
            } catch (Exception e) {
                return Result.error(
                        "解析AI生成题目结果失败: " + e.getMessage()
                );
            }

            if (results == null || results.isEmpty()) {
                return Result.error("AI未返回逐题生成结果");
            }

            // 8. 检查结果编号，避免缺题、重复或返回未知题目
            if (results.size() != configs.size()) {
                return Result.error("返回结果数量与题目配置数量不一致");
            }

            Set<String> returnedIds = new HashSet<>();

            for (Map<String, Object> item : results) {
                if (item == null || item.get("questionId") == null) {
                    return Result.error("逐题结果缺少questionId");
                }

                String questionId =
                        String.valueOf(item.get("questionId"));

                if (!questionIds.contains(questionId)) {
                    return Result.error(
                            "返回了未知的题目编号：" + questionId
                    );
                }

                if (!returnedIds.add(questionId)) {
                    return Result.error(
                            "返回了重复的题目编号：" + questionId
                    );
                }

                Object status = item.get("status");

                if (!"success".equals(status)
                        && !"incompatible".equals(status)
                        && !"error".equals(status)) {
                    return Result.error(
                            "题目" + questionId
                                    + "缺少有效的生成状态"
                    );
                }
            }

            // 每题是否成功由status表示。
            // 即使部分题目无法覆盖KWA，也将结果交给前端逐题提示。
            return Result.success(results);

        } catch (Exception e) {
            return Result.error(
                    "AI生成题目发生异常: " + e.getMessage()
            );
        } finally {
            // 清理临时JSON结果文件
            if (jsonFile.exists() && !jsonFile.delete()) {
                System.out.println(
                        "警告：临时题目文件删除失败: "
                                + jsonFile.getAbsolutePath()
                );
            }
        }
    }
}