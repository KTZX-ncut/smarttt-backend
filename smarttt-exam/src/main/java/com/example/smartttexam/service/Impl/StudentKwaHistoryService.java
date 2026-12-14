package com.example.smartttexam.service.Impl;
import com.example.smartttexam.dto.QuestionAIAnswerRequest;
import com.example.smartttexam.mapper.*;
import com.example.smartttexam.pojo.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.math.*;
import java.util.*;
@Service
public class StudentKwaHistoryService {
    @Autowired private StudentKwaHistoryMapper historyMapper;
    @Autowired private CmClassroomMapper classroomMapper;
    @Autowired private CmClassroomStudentMapper studentMapper;
    @Autowired private CmKwadictMapper kwaMapper;
    private void require(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
    private String text(Object value){return value==null?"":String.valueOf(value);}
    /** 批量查询一次，提供累计得分和时间可靠的 AI 作答批次。 */
    public List<Map<String,Object>> buildStudents(QuestionAIAnswerRequest request){
        String classroomId=request.getClassroomId();
        require(classroomId!=null && !classroomId.trim().isEmpty(),"请先选择课堂");
        String courseId=classroomMapper.getCourseIdByClassroomId(classroomId);
        require(courseId!=null,"当前课堂不存在");
        Set<String> members=new HashSet<>();
        for(CmClassroomStudent s:studentMapper.getStudentsByClassroomId(classroomId)) members.add(s.getUserId());
        List<String> studentIds=new ArrayList<>();
        for(Map<String,Object> s:request.getStudents()){
            require(s!=null,"学生信息不能为空");String id=text(s.get("studentId"));
            require(members.contains(id),"作答学生不属于当前课堂");require(!studentIds.contains(id),"作答学生不能重复");studentIds.add(id);
        }
        Map<String,CmKwadict> allowed=new HashMap<>();
        for(CmKwadict k:kwaMapper.getKwaByCourseId(courseId)) allowed.put(k.getId(),k);
        Set<String> selected=new LinkedHashSet<>();
        for(Map<String,Object> q:request.getQuestions()){
            require(q!=null,"题目不能为空");Object ids=q.get("selectedKwaIds");
            require(ids instanceof List && !((List<?>)ids).isEmpty(),"每道题必须配置KWA后才能模拟作答");
            for(Object value:(List<?>)ids){String id=text(value);require(allowed.containsKey(id),"题目KWA不属于当前课程");selected.add(id);}
        }
        Map<String,Map<String,List<Map<String,Object>>>> histories=new HashMap<>();
        for(Map<String,Object> row:historyMapper.findBatches(classroomId,studentIds,new ArrayList<>(selected)))
            histories.computeIfAbsent(text(row.get("studentId")),k->new HashMap<>()).computeIfAbsent(text(row.get("kwaId")),k->new ArrayList<>()).add(row);
        List<Map<String,Object>> result=new ArrayList<>();
        for(String studentId:studentIds){
            List<Map<String,Object>> knowledgeHistory=new ArrayList<>();
            for(String kwaId:selected){
                CmKwadict k=allowed.get(kwaId);Map<String,Object> entry=new LinkedHashMap<>();
                String name=text(k.getName());if(name.trim().isEmpty())name=text(k.getKeywordName());if(name.trim().isEmpty())name=kwaId;
                entry.put("kwaId",kwaId);entry.put("kwaName",name);
                List<Map<String,Object>> rows=histories.getOrDefault(studentId,Collections.emptyMap())
                        .getOrDefault(kwaId,Collections.emptyList());
                List<Map<String,Object>> batches=new ArrayList<>();
                long earned=0, total=0;
                for(Map<String,Object> row:rows){
                    long batchEarned=new BigDecimal(text(row.get("earnedScore"))).longValueExact();
                    long batchTotal=new BigDecimal(text(row.get("totalScore"))).longValueExact();
                    earned+=batchEarned;
                    total+=batchTotal;
                    if(row.get("batchTime")!=null){
                        Map<String,Object> batch=new LinkedHashMap<>();
                        batch.put("answerTime",row.get("batchTime"));
                        batch.put("earnedScore",batchEarned);
                        batch.put("totalScore",batchTotal);
                        batch.put("answerCount",row.get("answerCount"));
                        batches.add(batch);
                    }
                }
                entry.put("earnedScore",earned);
                entry.put("totalScore",total);
                entry.put("batches",batches);
                knowledgeHistory.add(entry);
            }
            Map<String,Object> student=new LinkedHashMap<>();student.put("studentId",studentId);student.put("knowledgeHistory",knowledgeHistory);result.add(student);
        }
        return result;
    }
}