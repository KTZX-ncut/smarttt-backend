package com.example.smartttexam.mapper;
import com.example.smartttexam.dto.QuestionTypeSetting;
import org.apache.ibatis.annotations.*;
import java.util.List;
@Mapper
public interface QuestionTypeMapper {
    @Select("SELECT COUNT(*) FROM cm_course WHERE id=#{id}")
    int courseExists(String id);
    @Select("SELECT COUNT(*) FROM cm_classroom WHERE id=#{id}")
    int classroomExists(String id);
    @Select("SELECT t.id queTypeId,COALESCE(q.name,t.name) name,COALESCE(q.status,t.status,0) status FROM tm_quetype_template t LEFT JOIN tm_quetype q ON q.queTypeId=t.id AND q.type=#{type} AND q.indexId=#{indexId} UNION ALL SELECT q.queTypeId,q.name,COALESCE(q.status,0) FROM tm_quetype q WHERE q.type=#{type} AND q.indexId=#{indexId} AND NOT EXISTS (SELECT 1 FROM tm_quetype_template t WHERE t.id=q.queTypeId) ORDER BY queTypeId")
    List<QuestionTypeSetting> list(@Param("type") String type,@Param("indexId") String indexId);
    @Insert("INSERT INTO tm_quetype (type,indexId,queTypeId,name,status) VALUES (#{type},#{indexId},#{item.queTypeId},#{item.name},#{item.status}) ON DUPLICATE KEY UPDATE status=VALUES(status)")
    int save(@Param("type") String type,@Param("indexId") String indexId,@Param("item") QuestionTypeSetting item);
}