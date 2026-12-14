package com.example.smartttexam.service;

import com.example.smartttexam.dto.*;
import com.example.smartttexam.pojo.CmClassroomStudent;
import java.util.List;
import org.springframework.web.multipart.MultipartFile;

public interface AiSimulationService {
    /** 解析并在一个事务内导入完整 CSV 数据集。 */
    Result importDataset(Token token, MultipartFile file);
    /** 将当前课堂选中的已判卷试卷导出为 CSV。 */
    byte[] exportDataset(Token token, List<String> ids);
    /** 分页查询当前课堂的模拟试卷。 */
    Result list(Token token, int page, int size, String keyword, String status);
    /** 创建当前课堂的模拟试卷草稿。 */
    Result create(Token token, AiSimulationCreateRequest request);
    /** 校验并保存试卷的题目配置。 */
    Result saveQuestions(Token token, String id, AiSimulationQuestionRequest request);
    /** 删除试卷及其题目和作答。 */
    Result delete(Token token, String id);
    /** 组装试卷、题目、学生作答和得分详情。 */
    Result detail(Token token, String id);
    /** 执行指定试卷阶段并保存结果与状态。 */
    Result execute(Token token, String id, String action, List<String> studentIds);
    /** 按课程 ID 查询可配置的 KWA。 */
    Result listCourseKwa(String courseId);
    /** 调用出题脚本生成并校验题目。 */
    Result generateQuestions(QuestionGenTestRequest request);
    /** 按课堂 ID 查询作答学生名单。 */
    List<CmClassroomStudent> listClassroomStudents(String classroomId);
    /** 结合学生 KWA 历史调用作答脚本。 */
    Result simulateStudentAnswers(QuestionAIAnswerRequest request);
    /** 调用判分脚本评阅学生作答。 */
    Result gradeStudentAnswers(QuestionAIJudgeRequest request);
}
