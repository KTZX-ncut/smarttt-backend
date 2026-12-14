package com.example.smartttexam.mapper;
import org.apache.ibatis.annotations.*;
import java.util.*;
@Mapper
public interface StudentKwaHistoryMapper {
    // 仅使用 AI 模拟试卷的已完成评分；一题关联多个 KWA 时分别作为各 KWA 的表现依据。
    // JSON成员判断避免KWA列表重复导致同一份作答重复计分，不访问真实作答明细表。
    @Select({"<script>",
        "SELECT a.studentId,k.id kwaId,COUNT(*) answerCount,SUM(a.score) earnedScore,SUM(q.fullScore) totalScore,",
        "DATE_FORMAT(a.answerTime,'%Y-%m-%dT%H:%i:%s.%fZ') batchTime,",
        "CASE WHEN a.answerTime IS NOT NULL THEN p.id END batchId",
        "FROM aijudge a JOIN ai_gen_question_test q ON q.id=a.questionId",
        "JOIN question_ai_list p ON p.id=q.questionListId JOIN cm_kwadict k ON k.courseid=(SELECT courseId FROM cm_classroom WHERE id=#{classroomId})",
        "WHERE p.classroomId=#{classroomId} AND p.status='graded' AND q.fullScore &gt; 0 AND a.score IS NOT NULL AND a.score &gt;= 0 AND a.score &lt;= q.fullScore",
        "AND a.studentId IN <foreach collection='studentIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
        "AND k.id IN <foreach collection='kwaIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
        "AND JSON_CONTAINS(IF(JSON_VALID(q.kwaId),q.kwaId,'[]'),JSON_QUOTE(k.id))",
        "GROUP BY a.studentId,k.id,batchTime,batchId ORDER BY batchTime,batchId", "</script>"})
    List<Map<String,Object>> findBatches(@Param("classroomId") String classroomId,@Param("studentIds") List<String> studentIds,@Param("kwaIds") List<String> kwaIds);
}