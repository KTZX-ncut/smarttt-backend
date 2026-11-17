package com.example.smartttexam.mapper;

import com.example.smartttexam.pojo.AiSimulationPaper;
import org.apache.ibatis.annotations.*;
import java.util.List;
import java.util.Map;

@Mapper
public interface AiSimulationMapper {
    @Insert("INSERT INTO question_ai_list (id,name,classroomId,status) VALUES (#{id},#{name},#{classroomId},'draft')")
    int insert(AiSimulationPaper paper);

    @Select("SELECT p.id,p.name,p.classroomId,p.status,(SELECT COUNT(*) FROM ai_gen_question_test q WHERE q.questionListId=p.id) questionCount,CASE WHEN p.status IN ('answered','grading','graded') THEN (SELECT COUNT(DISTINCT a.studentId) FROM aijudge a JOIN ai_gen_question_test q ON a.questionId=q.id WHERE q.questionListId=p.id) ELSE COALESCE(JSON_LENGTH(p.studentIdsJson),(SELECT COUNT(*) FROM cm_classroom_student s WHERE s.classroomId=p.classroomId)) END studentCount FROM question_ai_list p WHERE classroomId=#{classroomId} AND (#{keyword}='' OR LOCATE(#{keyword},name)>0) AND (#{status}='' OR status=#{status}) ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}")
    List<AiSimulationPaper> list(@Param("classroomId") String classroomId, @Param("keyword") String keyword, @Param("status") String status, @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM question_ai_list WHERE classroomId=#{classroomId} AND (#{keyword}='' OR LOCATE(#{keyword},name)>0) AND (#{status}='' OR status=#{status})")
    long count(@Param("classroomId") String classroomId, @Param("keyword") String keyword, @Param("status") String status);

    @Select("SELECT * FROM question_ai_list WHERE id=#{id} AND classroomId=#{classroomId}")
    AiSimulationPaper get(@Param("id") String id, @Param("classroomId") String classroomId);

    @Update("UPDATE question_ai_list SET status=#{running} WHERE id=#{id} AND classroomId=#{classroomId} AND status=#{expected}")
    int claim(@Param("id") String id, @Param("classroomId") String classroomId, @Param("expected") String expected, @Param("running") String running);

    @Update("UPDATE question_ai_list SET status=#{next} WHERE id=#{id} AND status=#{running}")
    int finish(@Param("id") String id, @Param("running") String running, @Param("next") String next);

    @Update("UPDATE question_ai_list SET studentIdsJson=#{studentIdsJson} WHERE id=#{id} AND classroomId=#{classroomId} AND status='configuring'")
    int saveStudents(@Param("id") String id, @Param("classroomId") String classroomId, @Param("studentIdsJson") String studentIdsJson);

    @Delete("DELETE a FROM aijudge a JOIN ai_gen_question_test q ON a.questionId=q.id WHERE q.questionListId=#{id}")
    int deletePaperAnswers(@Param("id") String id);

    @Delete("DELETE FROM ai_gen_question_test WHERE questionListId=#{id}")
    int deletePaperQuestions(@Param("id") String id);

    @Delete("DELETE FROM question_ai_list WHERE id=#{id} AND classroomId=#{classroomId} AND status='deleting'")
    int deletePaper(@Param("id") String id, @Param("classroomId") String classroomId);

    @Insert("INSERT INTO ai_gen_question_test (id,text,kwaId,fullScore,referenceAnswer,scoringRubric,questionListId,questionNo,type,locked) VALUES (#{id},#{question},#{kwaJson},#{fullScore},#{standardAnswer},#{scoringRubric},#{paperId},#{questionId},#{type},#{locked})")
    int insertQuestion(Map<String,Object> question);

    @Update("UPDATE ai_gen_question_test SET generationError=NULL,text=#{question},fullScore=#{fullScore},referenceAnswer=#{standardAnswer},scoringRubric=#{scoringRubric} WHERE id=#{id} AND questionListId=#{paperId} AND locked=0")
    int updateQuestion(Map<String,Object> question);

    @Update("UPDATE ai_gen_question_test SET generationError=IF(type=#{type} AND kwaId=#{kwaJson} AND fullScore=#{fullScore} AND text <=> #{question} AND referenceAnswer <=> #{standardAnswer} AND scoringRubric <=> #{scoringRubric},generationError,NULL),questionNo=#{questionId},type=#{type},kwaId=#{kwaJson},fullScore=#{fullScore},text=#{question},referenceAnswer=#{standardAnswer},scoringRubric=#{scoringRubric},locked=#{locked} WHERE id=#{id} AND questionListId=#{paperId}")
    int saveQuestion(Map<String,Object> question);

    @Update("UPDATE ai_gen_question_test SET generationError=#{message} WHERE id=#{id} AND questionListId=#{paperId} AND locked=0")
    int saveGenerationError(@Param("id") String id, @Param("paperId") String paperId, @Param("message") String message);

    @Delete("DELETE FROM ai_gen_question_test WHERE id=#{id} AND questionListId=#{paperId} AND locked=0")
    int deleteQuestion(@Param("id") String id, @Param("paperId") String paperId);

    @Select("SELECT DISTINCT a.studentId AS userId,COALESCE(u.username,a.studentId) AS userName,COALESCE(o.obsname,'') AS obsName FROM aijudge a JOIN ai_gen_question_test q ON a.questionId=q.id LEFT JOIN st_users u ON u.id=a.studentId LEFT JOIN sm_student s ON s.usersid=a.studentId LEFT JOIN sm_obs o ON o.id=s.obsid WHERE q.questionListId=#{id} ORDER BY userId")
    List<Map<String,Object>> participants(@Param("id") String id);

    @Select("SELECT id,locked,generationError,questionNo AS questionId,type,text AS question,fullScore,referenceAnswer AS standardAnswer,scoringRubric,kwaId AS kwaJson FROM ai_gen_question_test WHERE questionListId=#{id} ORDER BY questionNo,id")
    List<Map<String,Object>> questions(@Param("id") String id);

    @Insert("INSERT INTO aijudge (id,studentId,answer,questionId) VALUES (#{id},#{studentId},#{answer},#{questionId})")
    int insertAnswer(Map<String,Object> answer);

    @Update("UPDATE aijudge SET score=#{score} WHERE studentId=#{studentId} AND questionId=#{questionId}")
    int updateScore(Map<String,Object> score);

    @Select("SELECT a.studentId,a.answer,a.score,q.questionNo AS questionId FROM aijudge a JOIN ai_gen_question_test q ON a.questionId=q.id WHERE q.questionListId=#{id} ORDER BY a.studentId,q.questionNo")
    List<Map<String,Object>> answers(@Param("id") String id);
}
