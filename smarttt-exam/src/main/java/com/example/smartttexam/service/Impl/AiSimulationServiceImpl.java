package com.example.smartttexam.service.Impl;

import com.example.smartttexam.dto.*;
import com.example.smartttexam.mapper.*;
import com.example.smartttexam.pojo.*;
import com.example.smartttexam.service.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class AiSimulationServiceImpl implements AiSimulationService {
    @Autowired private AiSimulationMapper mapper;
    @Autowired private CmClassroomMapper classroomMapper;
    @Autowired private CmClassroomStudentMapper studentMapper;
    @Autowired private CmKwadictMapper kwaMapper;
    @Autowired private QuestionGenTestService generator;
    @Autowired private QuestionAIAnswerService answerService;
    @Autowired private QuestionAIJudgeService judgeService;
    @Autowired private PlatformTransactionManager transactionManager;
    private final ObjectMapper json = new ObjectMapper();

    private static Map<String,Object> map(Object... pairs) {
        Map<String,Object> value = new LinkedHashMap<>();
        for (int i=0; i<pairs.length; i+=2) value.put((String)pairs[i],pairs[i+1]);
        return value;
    }
    private static String id() { return UUID.randomUUID().toString().replace("-", ""); }
    private static String text(Object value) { return value == null ? "" : String.valueOf(value); }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalArgumentException(message); }
    private String encode(Object value) {
        try { return json.writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException("记录序列化失败",e); }
    }
    private String classroom(Token token) {
        require(token != null && !text(token.getId()).isEmpty(), "请先登录");
        String classroom = token.getObsid();
        require(classroom != null && classroomMapper.isCourse(classroom)==0 && classroomMapper.getCourseIdByClassroomId(classroom)!=null, "请先切换到具体课堂");
        return classroom;
    }
    private AiSimulationPaper paper(Token token, String id) {
        AiSimulationPaper paper = mapper.get(id,classroom(token));
        require(paper != null, "记录不存在或不属于当前课堂");
        return paper;
    }
    @Override
    public Result list(Token token, int page, int size, String keyword, String status) {
        String classroom = classroom(token);
        require(page>0 && page<=1000000 && size>0 && size<=100, "分页参数无效");
        return Result.success(map("records",mapper.list(classroom,text(keyword),text(status),size,(page-1)*size),"total",mapper.count(classroom,text(keyword),text(status))));
    }
    @Override
    @Transactional(rollbackFor=Exception.class)
    public Result create(Token token, AiSimulationCreateRequest request) {
        String classroom = classroom(token);
        require(request!=null && !text(request.getTitle()).trim().isEmpty() && request.getTitle().trim().length()<=80, "名称不能为空且不能超过80字");
        AiSimulationPaper paper = new AiSimulationPaper();
        paper.setId(id()); paper.setName(request.getTitle().trim()); paper.setClassroomId(classroom);
        mapper.insert(paper);
        return detail(token,paper.getId());
    }
    @Override
    @Transactional(rollbackFor=Exception.class)
    public Result delete(Token token, String id) {
        AiSimulationPaper paper=paper(token,id);
        require(Arrays.asList("draft","ready","answered","graded").contains(paper.getStatus()),"试卷正在执行任务，请完成后再删除");
        require(mapper.claim(id,paper.getClassroomId(),paper.getStatus(),"deleting")==1,"试卷状态已变化，请刷新后重试");
        mapper.deletePaperAnswers(id);
        mapper.deletePaperQuestions(id);
        require(mapper.deletePaper(id,paper.getClassroomId())==1,"试卷删除失败");
        return Result.success();
    }
    /** 保存老师配置及人工题目；只有出题前、作答前允许修改。 */
    @Override
    @Transactional(rollbackFor=Exception.class)
    public Result saveQuestions(Token token, String id, AiSimulationQuestionRequest request) {
        AiSimulationPaper paper=paper(token,id);
        require("draft".equals(paper.getStatus()) || "ready".equals(paper.getStatus()),"已开始作答或正在执行任务，不能修改题目");
        require(request!=null && request.getQuestions()!=null && request.getQuestions().size()<=40,"最多配置40道题目");
        require(mapper.claim(id,paper.getClassroomId(),paper.getStatus(),"configuring")==1,"记录正在被修改，请刷新重试");
        List<CmClassroomStudent> classroomStudents=studentMapper.getStudentsByClassroomId(paper.getClassroomId());
        if(request.getStudentIds()!=null) {
            List<String> selected=new ArrayList<>(new LinkedHashSet<>(request.getStudentIds()));
            Set<String> allowedStudents=classroomStudents.stream().map(CmClassroomStudent::getUserId).collect(Collectors.toSet());
            require(!selected.isEmpty(),"请至少选择一名作答学生");
            require(allowedStudents.containsAll(selected),"所选学生不属于当前课堂，请刷新名单重新选择");
            require(mapper.saveStudents(id,paper.getClassroomId(),encode(selected))==1,"作答学生保存失败");
        }
        List<Map<String,Object>> existing=mapper.questions(id);
        Set<String> allowed=kwaMapper.getKwaByCourseId(classroomMapper.getCourseIdByClassroomId(paper.getClassroomId())).stream().map(CmKwadict::getId).collect(Collectors.toSet());
        Set<String> retained=new HashSet<>();
        List<Map<String,Object>> values=new ArrayList<>();
        for(int i=0;i<request.getQuestions().size();i++) {
            AiSimulationQuestionRequest.Question q=request.getQuestions().get(i);
            require(q!=null && q.getType()!=null && q.getType()>=1 && q.getType()<=5,"题型必须为1至5");
            require(q.getFullScore()!=null && q.getFullScore()>=1 && q.getFullScore()<=100,"每题满分必须为1至100的整数");
            require(q.getSelectedKwaIds()!=null && !q.getSelectedKwaIds().isEmpty(),"每道题必须选择KWA");
            List<String> kwaIds=new ArrayList<>(new LinkedHashSet<>(q.getSelectedKwaIds()));
            require(allowed.containsAll(kwaIds),"所选KWA不属于当前课程");
            String questionId=text(q.getId());
            Map<String,Object> old=null;
            if(!questionId.isEmpty()) {
                old=match(existing,"id",questionId);
                require(retained.add(questionId),"题目ID重复");
            }
            Map<String,Object> value=map("id",questionId.isEmpty()?id():questionId,"paperId",id,"questionId",String.format("%02d",i+1),"type",q.getType(),"kwaJson",encode(kwaIds),"fullScore",q.getFullScore(),"question",text(q.getQuestion()),"standardAnswer",text(q.getStandardAnswer()),"scoringRubric",text(q.getScoringRubric()),"locked",q.isLocked()?1:0);
            if(old!=null && locked(old) && q.isLocked()) {
                require(text(old.get("question")).equals(text(q.getQuestion())) && text(old.get("standardAnswer")).equals(text(q.getStandardAnswer())) && text(old.get("scoringRubric")).equals(text(q.getScoringRubric())) && text(old.get("type")).equals(text(q.getType())) && number(old.get("fullScore")).compareTo(number(q.getFullScore()))==0 && text(old.get("kwaJson")).equals(encode(kwaIds)),"请先解锁题目再修改内容");
            }
            require(!q.isLocked() || complete(value),"锁定前请填写完整题干和参考答案");
            values.add(value);
        }
        for(Map<String,Object> old:existing) if(!retained.contains(text(old.get("id")))) {
            require(!locked(old),"请先解锁题目再删除");
            require(mapper.deleteQuestion(text(old.get("id")),id)==1,"题目删除失败");
        }
        for(Map<String,Object> value:values) {
            if(retained.contains(text(value.get("id")))) require(mapper.saveQuestion(value)==1,"题目保存失败");
            else mapper.insertQuestion(value);
        }
        String next=!values.isEmpty() && values.stream().allMatch(AiSimulationServiceImpl::complete)?"ready":"draft";
        require(mapper.finish(id,"configuring",next)==1,"记录状态已变化");
        return detail(token,id);
    }
    private static boolean locked(Map<String,Object> question) {
        Object value=question.get("locked");
        return Boolean.TRUE.equals(value) || (value instanceof Number && ((Number)value).intValue()!=0);
    }
    private static boolean complete(Map<String,Object> question) {
        return !text(question.get("question")).trim().isEmpty() && !text(question.get("standardAnswer")).trim().isEmpty();
    }
    @Override
    public Result detail(Token token, String id) {
        AiSimulationPaper paper = paper(token,id);
        // 不修改 MyBatis 一级缓存中的 Map；重复读取详情时仍需原始 kwaJson。
        List<Map<String,Object>> questions = mapper.questions(id).stream()
                .map(q -> new LinkedHashMap<String,Object>(q)).collect(Collectors.toList());
        for(Map<String,Object> q:questions) {
            try { q.put("selectedKwaIds",json.readValue(text(q.remove("kwaJson")),List.class)); }
            catch(Exception e) { throw new IllegalStateException("KWA数据无法读取",e); }
        }
        List<Map<String,Object>> answerRows=mapper.answers(id);
        List<Map<String,Object>> students=answerRows.isEmpty()
                ? json.convertValue(selectedStudents(paper),new TypeReference<List<Map<String,Object>>>(){})
                : mapper.participants(id);
        Map<String,Map<String,Object>> answers=new LinkedHashMap<>(), scores=new LinkedHashMap<>();
        for(Map<String,Object> item:answerRows) {
            String studentId=text(item.get("studentId"));
            Map<String,Object> answer=answers.computeIfAbsent(studentId,k -> map("studentId",k,"answers",new ArrayList<Map<String,Object>>()));
            entries(answer,"answers").add(map("questionId",item.get("questionId"),"answer",item.get("answer")));
            if(item.get("score")!=null) {
                Map<String,Object> score=scores.computeIfAbsent(studentId,k -> map("studentId",k,"scores",new ArrayList<Map<String,Object>>()));
                entries(score,"scores").add(map("questionId",item.get("questionId"),"score",item.get("score")));
            }
        }
        return Result.success(map("id",paper.getId(),"title",paper.getName(),"classroomId",paper.getClassroomId(),"status",paper.getStatus(),"questions",questions,"generationErrors",questions.stream().filter(q -> !text(q.get("generationError")).isEmpty()).map(q -> map("questionId",q.get("questionId"),"message",q.get("generationError"))).collect(Collectors.toList()),"studentIds",students.stream().map(s -> text(s.get("userId"))).collect(Collectors.toList()),"students",students,"answers",new ArrayList<>(answers.values()),"scores",new ArrayList<>(scores.values())));
    }
    private List<CmClassroomStudent> selectedStudents(AiSimulationPaper paper) {
        List<CmClassroomStudent> all=studentMapper.getStudentsByClassroomId(paper.getClassroomId());
        if(paper.getStudentIdsJson()==null) return all; // 旧试卷默认全班。
        try {
            List<String> selected=json.readValue(paper.getStudentIdsJson(),new TypeReference<List<String>>(){});
            Set<String> available=all.stream().map(CmClassroomStudent::getUserId).collect(Collectors.toSet());

            return all.stream().filter(s -> selected.contains(s.getUserId())).collect(Collectors.toList());
        } catch(java.io.IOException e) { throw new IllegalStateException("作答学生配置无法读取",e); }
    }
    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> entries(Map<String,Object> value,String key) { return (List<Map<String,Object>>)value.get(key); }
    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> resultData(Result result) {
        require(result!=null && Integer.valueOf(200).equals(result.getCode()),result==null?"AI服务未返回结果":result.getMsg());
        require(result.getData() instanceof List,"AI返回格式无效");
        return json.convertValue(result.getData(),new TypeReference<List<Map<String,Object>>>(){});
    }
    @Override
    public Result execute(Token token, String id, String action) {
        AiSimulationPaper paper=paper(token,id);
        String previous, running, next;
        if("generate".equals(action)) {
            require("draft".equals(paper.getStatus()) || "ready".equals(paper.getStatus()),"当前状态不允许重新出题");
            previous=paper.getStatus();running="generating";next="ready";
        }
        else if("answer".equals(action)) { previous="ready";running="answering";next="answered"; }
        else if("judge".equals(action)) { previous="answered";running="grading";next="graded"; }
        else return Result.error("不支持的操作");
        require(mapper.claim(id,paper.getClassroomId(),previous,running)==1,"当前状态不允许此操作，或已有请求正在执行，请刷新记录");
        try {
            Map<String,Object> detail=(Map<String,Object>)detail(token,id).getData();
            List<Map<String,Object>> questions=entries(detail,"questions"), students=entries(detail,"students");
            List<Map<String,Object>> output;
            List<Map<String,Object>> pending=questions.stream().filter(q -> !locked(q)).collect(Collectors.toList());
            List<Map<String,Object>> generationErrors=new ArrayList<>();
            if("generate".equals(action)) {
                require(!questions.isEmpty(),"请先配置题目");
                require(!pending.isEmpty(),"全部题目已锁定，无需AI出题");
                QuestionGenTestRequest request=new QuestionGenTestRequest();
                request.setCourseId(classroomMapper.getCourseIdByClassroomId(paper.getClassroomId()));
                request.setClassroomId(paper.getClassroomId());
                List<QuestionGenTestRequest.QuestionConfig> configs=new ArrayList<>(); int objective=0;
                for(Map<String,Object> q:pending) {
                    int type=((Number)q.get("type")).intValue(); if(type!=5) objective++;
                    configs.add(new QuestionGenTestRequest.QuestionConfig(text(q.get("questionId")),type,json.convertValue(q.get("selectedKwaIds"),new TypeReference<List<String>>(){}),number(q.get("fullScore")).intValueExact(),"REQUIRE_ALL_IN_ONE_QUESTION"));
                }
                request.setQuestionConfigs(configs);request.setQuestionCount(configs.size());request.setObjectiveQuestionCount(objective);request.setSubjectiveQuestionCount(configs.size()-objective);
                output=resultData(generator.questionGenTest(request));
                require(output.size()==pending.size(),"返回题目数量不完整");
                List<Map<String,Object>> valid=new ArrayList<>();
                for(Map<String,Object> q:pending) {
                    Map<String,Object> item=match(output,"questionId",text(q.get("questionId")));
                    try { validateQuestions(Collections.singletonList(q),Collections.singletonList(item));valid.add(item); }
                    catch(IllegalArgumentException error) { generationErrors.add(map("questionId",q.get("questionId"),"message",("incompatible".equals(item.get("status"))?"无法组合：":"出题失败：")+error.getMessage())); }
                }
                output=valid;
            } else if("answer".equals(action)) {
                require(!questions.isEmpty() && questions.stream().allMatch(AiSimulationServiceImpl::complete),"请先完成所有题干和参考答案");
                if(paper.getStudentIdsJson()!=null) {
                    List<String> selected=json.convertValue(json.readTree(paper.getStudentIdsJson()),new TypeReference<List<String>>(){});
                    require(selected.size()==students.size(),"所选学生已不在当前课堂，请重新配置作答学生");
                }
                require(!students.isEmpty(),"请先选择作答学生");
                QuestionAIAnswerRequest request=new QuestionAIAnswerRequest(); request.setClassroomId(paper.getClassroomId()); request.setQuestions(questions);
                request.setStudents(students.stream().map(s -> map("studentId",text(s.get("userId")))).collect(Collectors.toList()));
                output=resultData(answerService.aiAnswer(request)); validateStudents(students,questions,output,"answers");
            } else {
                QuestionAIJudgeRequest request=new QuestionAIJudgeRequest();request.setQuestions(questions);request.setStudents(entries(detail,"answers"));
                output=resultData(judgeService.aiJudge(request));validateStudents(students,questions,output,"scores");
            }
            // AI 调用不占用数据库事务；每一步的结果与状态在同一短事务中提交。
            final List<Map<String,Object>> results=output;
            new TransactionTemplate(transactionManager).execute(transaction -> {
                if("generate".equals(action)) {
                    for(Map<String,Object> value:results) {
                        Map<String,Object> q=match(pending,"questionId",text(value.get("questionId")));
                        require(mapper.updateQuestion(map("id",q.get("id"),"paperId",id,"question",value.get("question"),"fullScore",value.get("score"),"standardAnswer",value.get("referenceAnswer"),"scoringRubric",value.get("scoringRubric")))==1,"题目保存失败");
                    }
                    for(Map<String,Object> error:generationErrors) {
                        Map<String,Object> q=match(pending,"questionId",text(error.get("questionId")));
                        require(mapper.saveGenerationError(text(q.get("id")),id,text(error.get("message")))==1,"出题提示保存失败");
                    }
                } else {
                    for(Map<String,Object> student:results) {
                        for(Map<String,Object> value:entries(student,"answer".equals(action)?"answers":"scores")) {
                            Map<String,Object> q=match(questions,"questionId",text(value.get("questionId")));
                            if("answer".equals(action)) mapper.insertAnswer(map("id",id(),"studentId",student.get("studentId"),"answer",value.get("answer"),"questionId",q.get("id")));
                            else require(mapper.updateScore(map("studentId",student.get("studentId"),"score",value.get("score"),"questionId",q.get("id")))==1,"待评分作答不存在或重复");
                        }
                    }
                }
                String savedStatus=next;
                if("generate".equals(action)) savedStatus=mapper.questions(id).stream().allMatch(AiSimulationServiceImpl::complete)?"ready":"draft";
                require(mapper.finish(id,running,savedStatus)==1,"记录状态已变化，保存失败"); return null;
            });
            Result result=detail(token,id);
            ((Map<String,Object>)result.getData()).put("generationErrors",generationErrors);
            return result;
        } catch(Exception e) {
            String message=text(e.getMessage()); if(message.length()>2000) message=message.substring(0,2000);
            mapper.finish(id,running,previous);
            return Result.error(message.isEmpty()?"处理失败，请重试":message);
        }
    }
    private static Map<String,Object> match(List<Map<String,Object>> values,String key,String id) {
        List<Map<String,Object>> matches=values.stream().filter(v -> id.equals(text(v.get(key)))).collect(Collectors.toList());
        require(matches.size()==1,"AI返回编号缺失或重复："+id);return matches.get(0);
    }
    private void validateQuestions(List<Map<String,Object>> configs,List<Map<String,Object>> output) {
        require(output.size()==configs.size(),"返回题目数量不完整");
        for(Map<String,Object> q:configs) {
            Map<String,Object> value=match(output,"questionId",text(q.get("questionId")));
            require("success".equals(value.get("status")),text(value.get("reason")).isEmpty()?"题目生成失败":text(value.get("reason")));
            require(!text(value.get("question")).trim().isEmpty() && text(value.get("type")).equals(text(q.get("type"))),"题目内容或题型不符合配置");
            BigDecimal score=number(value.get("score"));require(score.compareTo(number(q.get("fullScore")))==0,"生成题目分值与配置不一致");require(score.compareTo(BigDecimal.ONE)>=0 && score.compareTo(new BigDecimal("100"))<=0,"题目分值无效");
            List<String> covered=json.convertValue(value.get("coveredKwaIds"),new TypeReference<List<String>>(){});
            require(covered!=null && covered.containsAll(json.convertValue(q.get("selectedKwaIds"),new TypeReference<List<String>>(){})),"生成题目未覆盖所选KWA");
            require(!(value.get("missingKwaIds") instanceof List) || ((List<?>)value.get("missingKwaIds")).isEmpty(),"生成题目缺少KWA");
        }
    }
    private static BigDecimal number(Object value) {
        try { BigDecimal n=new BigDecimal(text(value)); require(n.scale()<=2,"分值最多保留两位小数");return n; }
        catch(NumberFormatException e) { throw new IllegalArgumentException("评分或分值无效"); }
    }
    private static void validateStudents(List<Map<String,Object>> students,List<Map<String,Object>> questions,List<Map<String,Object>> output,String field) {
        require(output.size()==students.size(),"返回学生人数不完整");
        for(Map<String,Object> student:students) {
            Map<String,Object> value=match(output,"studentId",text(student.get("userId")));
            require(value.get(field) instanceof List,"学生作答或评分格式无效");
            List<Map<String,Object>> results=entries(value,field);require(results.size()==questions.size(),"学生作答或评分不完整");
            for(Map<String,Object> q:questions) {
                Map<String,Object> item=match(results,"questionId",text(q.get("questionId")));
                // 空字符串表示学生未作答；缺失、null 或非字符串仍属于无效结果。
                if("answers".equals(field)) require(item.get("answer") instanceof String,"学生答案必须为字符串，未作答请返回空字符串");
                else { BigDecimal score=number(item.get("score"));require(score.signum()>=0 && score.compareTo(number(q.get("fullScore")))<=0,"学生评分超出题目分值"); }
            }
        }
    }
}
