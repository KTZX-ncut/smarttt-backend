package com.example.smartttexam.service.Impl;

import com.example.smartttexam.Utils.PythonRunner;
import org.springframework.beans.factory.annotation.Value;
import java.io.File;
import com.example.smartttexam.dto.*;
import com.example.smartttexam.mapper.*;
import com.example.smartttexam.pojo.*;
import com.example.smartttexam.service.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class AiSimulationServiceImpl implements AiSimulationService {
    /** 读写试卷、题目和作答记录。 */
    @Autowired private AiSimulationMapper mapper;
    /** 查询课堂及其所属课程。 */
    @Autowired private CmClassroomMapper classroomMapper;
    /** 查询课堂学生名单。 */
    @Autowired private CmClassroomStudentMapper studentMapper;
    /** 查询课程 KWA 字典。 */
    @Autowired private CmKwadictMapper kwaMapper;
    /** 在 AI 调用结束后控制结果写入事务。 */
    @Autowired private PlatformTransactionManager transactionManager;
    /** 转换数据库及 AI 请求中的 JSON 数据。 */
    private final ObjectMapper json = new ObjectMapper();

    /** 按键值对构建有序业务记录。 */
    private static Map<String,Object> map(Object... pairs) {
        Map<String,Object> value = new LinkedHashMap<>();
        for (int i=0; i<pairs.length; i+=2) value.put((String)pairs[i],pairs[i+1]);
        return value;
    }
    /** 生成试卷、题目或作答的数据库 ID。 */
    private static String id() { return UUID.randomUUID().toString().replace("-", ""); }
    /** 将业务字段转为非空字符串。 */
    private static String text(Object value) { return value == null ? "" : String.valueOf(value); }
    /** 校验业务条件并返回可显示的错误。 */
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalArgumentException(message); }
    /** 将业务值编码为 JSON。 */
    private String encode(Object value) {
        try { return json.writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException("记录序列化失败",e); }
    }
    /** 读取并校验登录用户的当前课堂。 */
    private String classroom(Token token) {
        require(token != null && !text(token.getId()).isEmpty(), "请先登录");
        String classroom = token.getObsid();
        require(classroom != null && classroomMapper.isCourse(classroom)==0 && classroomMapper.getCourseIdByClassroomId(classroom)!=null, "请先切换到具体课堂");
        return classroom;
    }
    /** 读取当前课堂下的指定试卷。 */
    private AiSimulationPaper paper(Token token, String id) {
        // 通过课堂限制取得的试卷记录。
        AiSimulationPaper paper = mapper.get(id,classroom(token));
        require(paper != null, "记录不存在或不属于当前课堂");
        // 通过课堂限制取得的试卷记录。
        return paper;
    }
    /** 解析并在一个事务内导入完整 CSV 数据集。 */
    @Override
    @Transactional
    public Result importDataset(Token token, MultipartFile file) {
        // 本次操作限定的课堂。
        String classroomId = classroom(token);
        require(!file.isEmpty(), "请选择包含数据的 CSV 文件");
        // 目标课堂允许引用的学生 ID。
        Set<String> allowedStudents = studentMapper.getStudentsByClassroomId(classroomId).stream()
                .map(CmClassroomStudent::getUserId).collect(Collectors.toSet());
        // 目标课程允许引用的 KWA ID。
        Set<String> allowedKwas = kwaMapper.getKwaByCourseId(classroomMapper.getCourseIdByClassroomId(classroomId)).stream()
                .map(CmKwadict::getId).collect(Collectors.toSet());
        // 按文件标识去重的待导入试卷。
        Map<String, Map<String,Object>> papers = new LinkedHashMap<>();
        // 当前阶段涉及的题目记录。
        Map<List<String>, Map<String,Object>> questions = new LinkedHashMap<>();
        // 作答记录集合。
        List<Map<String,Object>> answers = new ArrayList<>();
        // 用于检测重复作答的学生与题目组合。
        Set<List<String>> studentQuestions = new HashSet<>();
        try (PushbackReader reader = new PushbackReader(new InputStreamReader(file.getInputStream(),
                     StandardCharsets.UTF_8.newDecoder()))) {
            int first = reader.read();
            if (first != -1 && first != 0xFEFF) reader.unread(first);
            try (CSVParser csv = CSVFormat.RFC4180.withFirstRecordAsHeader().parse(reader)) {
                // 上传文件声明的列名。
                List<String> headers = csv.getHeaderNames();
                require(new HashSet<>(headers).size() == headers.size(), "CSV 列名重复");
                require(headers.containsAll(Arrays.asList("paper.name", "question.questionNo", "question.text",
                        "question.kwaId", "question.fullScore", "question.referenceAnswer", "question.type",
                        "answer.studentId", "answer.answer", "answer.score")), "CSV 缺少试卷、题目或作答必需列");
                for (CSVRecord row : csv) {
                    try {
                        readDatasetRow(row, classroomId, allowedStudents, allowedKwas,
                                papers, questions, answers, studentQuestions);
                    } catch (IllegalArgumentException | java.time.DateTimeException error) {
                        throw new IllegalArgumentException("CSV 第 " + row.getRecordNumber() + " 条数据：" + error.getMessage());
                    }
                }
            }
        } catch (IOException | IllegalStateException error) {
            throw new IllegalArgumentException("无法读取 CSV，请检查文件编码和格式");
        }
        require(!answers.isEmpty(), "CSV 没有作答记录");
        insertDatasetRows(papers.values(), mapper::insertDatasetPapers);
        insertDatasetRows(questions.values(), mapper::insertDatasetQuestions);
        insertDatasetRows(answers, mapper::insertDatasetAnswers);
        return Result.success(map("paperCount", papers.size(), "questionCount", questions.size(), "answerCount", answers.size()));
    }

    /** 校验一条 CSV 作答并合并其试卷与题目。 */
    private void readDatasetRow(CSVRecord row, String classroomId, Set<String> allowedStudents, Set<String> allowedKwas,
                                // 当前阶段涉及的题目记录。
                                Map<String,Map<String,Object>> papers, Map<List<String>,Map<String,Object>> questions,
                                // 作答记录集合。
                                List<Map<String,Object>> answers, Set<List<String>> studentQuestions) {
        require(row.isConsistent(), "列数与表头不一致");
        // 文件里的试卷名称。
        String name = datasetCell(row, "paper.name");
        // 文件内用于归并试卷的标识。
        String paperKey = datasetCell(row, "paper.id");
        // 文件声明的试卷状态。
        String status = datasetCell(row, "paper.status");
        // 文件保存的试卷学生范围。
        String configuredStudents = datasetCell(row, "paper.studentIdsJson");
        require(!text(name).trim().isEmpty() && name.length() <= 255, "试卷名称无效");
        require(status == null || "graded".equals(status), "只能导入已完成判卷的试卷");
        validateDatasetIds(configuredStudents, allowedStudents, "配置学生", false);
        // 题目行引用的原试卷 ID。
        String paperRef = datasetCell(row, "question.questionListId");
        require(paperRef == null || paperRef.equals(paperKey), "题目所关联的试卷 ID 不一致");
        // 通过课堂限制取得的试卷记录。
        Map<String,Object> paper = datasetEntity(papers, text(paperKey).isEmpty() ? name : paperKey,
                map("name",name,"classroomId",classroomId,"studentIdsJson",configuredStudents), "试卷");

        // 试卷内用于展示和匹配的题号。
        String questionNo = datasetCell(row, "question.questionNo");
        // 文件里的原题目 ID。
        String questionKey = datasetCell(row, "question.id");
        // 作答行引用的原题目 ID。
        String questionRef = datasetCell(row, "answer.questionId");
        require(questionRef == null || questionRef.equals(questionKey), "作答所关联的题目 ID 不一致");
        require(!text(questionNo).trim().isEmpty() && questionNo.length() <= 32, "题号无效");
        // 本次需要读取或校验的题目。
        String question = datasetCell(row, "question.text");
        // 题目的参考答案文本。
        String referenceAnswer = datasetCell(row, "question.referenceAnswer");
        require(!text(question).trim().isEmpty() && !text(referenceAnswer).trim().isEmpty(), "题干和参考答案不能为空");
        // 题目关联的 KWA ID 列表。
        String kwa = datasetCell(row, "question.kwaId");
        validateDatasetIds(kwa, allowedKwas, "KWA", true);
        // 当前题目的满分。
        BigDecimal fullScore = number(datasetCell(row, "question.fullScore"));
        // 题型编码。
        BigDecimal type = number(datasetCell(row, "question.type"));
        // 题目的锁定标记。
        String locked = datasetCell(row, "question.locked");
        require(fullScore.signum()>0 && fullScore.compareTo(new BigDecimal("100"))<=0, "题目满分无效");
        require(type.signum()>0 && type.compareTo(new BigDecimal("5"))<=0, "题型无效");
        require(locked == null || "0".equals(locked) || "1".equals(locked), "题目锁定值无效");
        // 关联题目与试卷的数据库 ID。
        String paperId = text(paper.get("id"));
        // 归并后用于入库的题目记录。
        Map<String,Object> savedQuestion = datasetEntity(questions, Arrays.asList(paperId, questionNo),
                map("sourceId",questionKey,"paperId",paperId,"number",questionNo,"text",question,"kwaId",kwa,
                        "fullScore",fullScore,"type",type,"referenceAnswer",referenceAnswer,
                        "scoringRubric",datasetCell(row,"question.scoringRubric"),"locked","1".equals(locked)?1:0), "题目");
        // 与当前作答相关的学生。
        String student = datasetCell(row, "answer.studentId");
        // 当前作答所属题目的标识。
        String questionId = text(savedQuestion.get("id"));
        require(allowedStudents.contains(student), "作答学生不属于当前课堂");
        require(studentQuestions.add(Arrays.asList(student, questionId)), "同一学生的题目作答重复");
        // 本条作答的得分。
        BigDecimal score = number(datasetCell(row, "answer.score"));
        require(score.signum()>=0 && score.compareTo(fullScore)<=0, "得分超出题目分值");
        // 作答时间的原始文本。
        String time = datasetCell(row, row.isMapped("answer.answerTime") ? "answer.answerTime" : "answer.answeredAt");
        if (time != null) {
            require(time.matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,3})?"), "作答时间格式无效");
            LocalDateTime.parse(time.replace(' ', 'T'));
        }
        answers.add(map("id",id(),"studentId",student,"questionId",questionId,"score",score,
                "answer",datasetCell(row,"answer.answer"),"answerTime",time));
    }

    /** 校验文件中引用的学生或 KWA ID。 */
    private void validateDatasetIds(String value, Set<String> allowed, String label, boolean required) {
        if (value == null && !required) return;
        List<String> values;
        try { values = json.readValue(value, new TypeReference<List<String>>(){}); }
        catch (Exception error) { throw new IllegalArgumentException(label + "列表格式无效"); }
        require(values != null && (!required || !values.isEmpty()) && allowed.containsAll(values),
                label + "列表包含当前课堂或课程中不存在的 ID");
    }

    /** 读取 CSV 单元格并还原空值及转义内容。 */
    private static String datasetCell(CSVRecord row, String column) {
        if (!row.isMapped(column)) return null;
        String value = row.get(column.replace('.', '_'));
        if ("\\N".equals(value)) return null;
        if (value.startsWith("\\\\") || value.startsWith("'")) return value.substring(1);
        return value;
    }

    /** 为首次出现的文件记录生成 ID，并验证随后各行一致。 */
    private static <K> Map<String,Object> datasetEntity(Map<K,Map<String,Object>> entities, K key,
                                                        Map<String,Object> row, String label) {
        Map<String,Object> existing = entities.putIfAbsent(key, row);
        if (existing == null) {
            row.put("id", id());
            return row;
        }
        require(row.entrySet().stream().allMatch(field -> Objects.equals(field.getValue(), existing.get(field.getKey()))),
                "同一" + label + "的字段不一致");
        return existing;
    }

    /** 按固定上限分批写入并检查写入条数。 */
    private static void insertDatasetRows(Collection<Map<String,Object>> rows,
                                          java.util.function.ToIntFunction<List<Map<String,Object>>> insert) {
        // 本次提交给 Mapper 的记录批次。
        List<Map<String,Object>> batch = new ArrayList<>(100);
        for (Map<String,Object> row : rows) {
            batch.add(row);
            if (batch.size() == 100) {
                require(insert.applyAsInt(batch) == batch.size(), "数据集写入不完整");
                batch.clear();
            }
        }
        if (!batch.isEmpty()) require(insert.applyAsInt(batch) == batch.size(), "数据集写入不完整");
    }

    /** 定义 CSV 列名及其固定顺序。 */
    private static final List<String> DATASET_COLUMNS = Arrays.asList(
            "paper.id", "paper.name", "paper.classroomId", "paper.status",
            "paper.studentIdsJson", "question.id", "question.text", "question.kwaId",
            "question.fullScore", "question.referenceAnswer", "question.scoringRubric", "question.questionListId",
            "question.questionNo", "question.type", "question.locked", "answer.id",
            "answer.studentId", "answer.score", "answer.answer", "answer.questionId",
            "answer.answerTime");

    /** 将当前课堂选中的已判卷试卷导出为 CSV。 */
    @Override
    public byte[] exportDataset(Token token, List<String> ids) {
        // 本次操作限定的课堂。
        String classroomId = classroom(token);
        require(ids != null && !ids.isEmpty(), "请选择已完成判卷的试卷");
        // 本次操作选择的 ID 集合。
        Set<String> selectedIds = new LinkedHashSet<>(ids);
        require(selectedIds.stream().allMatch(id -> id != null && !id.trim().isEmpty()), "试卷 ID 无效");

        // 正在读取或生成的 CSV。
        StringBuilder csv = new StringBuilder("\uFEFF");
        csv.append(DATASET_COLUMNS.stream().map(AiSimulationServiceImpl::csvCell).collect(Collectors.joining(",")))
                .append("\r\n");
        // 已从数据库返回的试卷 ID。
        Set<String> exportedIds = new HashSet<>();
        for (Map<String,String> row : mapper.datasetRows(classroomId, selectedIds)) {
            exportedIds.add(row.get("paper_id"));
            // 当前正在写出的 CSV 行。
            StringJoiner line = new StringJoiner(",");
            for (String column : DATASET_COLUMNS) {
                String value = row.get(column.replace('.', '_'));
                line.add(csvCell("answer.answer".equals(column) ? text(value) : value));
            }
            csv.append(line).append("\r\n");
        }
        require(exportedIds.equals(selectedIds), "部分试卷不属于当前课堂、已删除或尚未完成出题、作答与判卷，请刷新后重新选择");
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** 编码 CSV 单元格并保留可逆的文本转义。 */
    private static String csvCell(String value) {
        // 双引号遵循 CSV 转义。NULL 使用 \N，原有反斜杠和前置单引号可逆转义。
        if (value == null) value = "\\N";
        else if (value.startsWith("\\")) value = "\\" + value;
        else if (value.startsWith("'") || (!value.isEmpty()
                && ("=+−-@＝＋－＠\t\r\n".indexOf(value.charAt(0)) >= 0
                || value.replaceFirst("^\\s+", "").matches("(?s)^[=+−@＝＋－＠].*")))) {
            value = "'" + value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    /** 分页查询当前课堂的模拟试卷。 */
    @Override
    public Result list(Token token, int page, int size, String keyword, String status) {
        String classroom = classroom(token);
        require(page>0 && page<=1000000 && size>0 && size<=100, "分页参数无效");
        return Result.success(map("records",mapper.list(classroom,text(keyword),text(status),size,(page-1)*size),"total",mapper.count(classroom,text(keyword),text(status))));
    }
    /** 创建当前课堂的模拟试卷草稿。 */
    @Override
    @Transactional(rollbackFor=Exception.class)
    public Result create(Token token, AiSimulationCreateRequest request) {
        String classroom = classroom(token);
        require(request!=null && !text(request.getTitle()).trim().isEmpty() && request.getTitle().trim().length()<=80, "名称不能为空且不能超过80字");
        // 通过课堂限制取得的试卷记录。
        AiSimulationPaper paper = new AiSimulationPaper();
        paper.setId(id()); paper.setName(request.getTitle().trim()); paper.setClassroomId(classroom);
        mapper.insert(paper);
        return detail(token,paper.getId());
    }
    /** 删除试卷及其题目和作答。 */
    @Override
    @Transactional(rollbackFor=Exception.class)
    public Result delete(Token token, String id) {
        // 通过课堂限制取得的试卷记录。
        AiSimulationPaper paper=paper(token,id);
        require(Arrays.asList("draft","ready","answered","graded").contains(paper.getStatus()),"试卷正在执行任务，请完成后再删除");
        require(mapper.claim(id,paper.getClassroomId(),paper.getStatus(),"deleting")==1,"试卷状态已变化，请刷新后重试");
        mapper.deletePaperAnswers(id);
        mapper.deletePaperQuestions(id);
        require(mapper.deletePaper(id,paper.getClassroomId())==1,"试卷删除失败");
        return Result.success();
    }
    /** 保存老师配置及人工题目；只有出题前、作答前允许修改。 */
    /** 校验并保存试卷的题目配置。 */
    @Override
    @Transactional(rollbackFor=Exception.class)
    public Result saveQuestions(Token token, String id, AiSimulationQuestionRequest request) {
        // 通过课堂限制取得的试卷记录。
        AiSimulationPaper paper=paper(token,id);
        require("draft".equals(paper.getStatus()) || "ready".equals(paper.getStatus()),"已开始作答或正在执行任务，不能修改题目");
        require(request!=null && request.getQuestions()!=null && request.getQuestions().size()<=40,"最多配置40道题目");
        require(mapper.claim(id,paper.getClassroomId(),paper.getStatus(),"configuring")==1,"记录正在被修改，请刷新重试");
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
            // 当前作答所属题目的标识。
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
    /** 判断题目是否已锁定。 */
    private static boolean locked(Map<String,Object> question) {
        Object value=question.get("locked");
        return Boolean.TRUE.equals(value) || (value instanceof Number && ((Number)value).intValue()!=0);
    }
    /** 判断题目是否具备进入作答阶段的内容。 */
    private static boolean complete(Map<String,Object> question) {
        return !text(question.get("question")).trim().isEmpty() && !text(question.get("standardAnswer")).trim().isEmpty();
    }
    /** 组装试卷、题目、学生作答和得分详情。 */
    @Override
    public Result detail(Token token, String id) {
        // 通过课堂限制取得的试卷记录。
        AiSimulationPaper paper = paper(token,id);
        // 不修改 MyBatis 一级缓存中的 Map；重复读取详情时仍需原始 kwaJson。
        List<Map<String,Object>> questions = mapper.questions(id).stream()
                .map(q -> new LinkedHashMap<String,Object>(q)).collect(Collectors.toList());
        for(Map<String,Object> q:questions) {
            try { q.put("selectedKwaIds",json.readValue(text(q.remove("kwaJson")),List.class)); }
            catch(Exception e) { throw new IllegalStateException("KWA数据无法读取",e); }
        }
        // 数据库返回的原始作答及评分行。
        List<Map<String,Object>> answerRows=mapper.answers(id);
        // 当前流程涉及的学生集合。
        List<Map<String,Object>> students=answerRows.isEmpty()
                ? json.convertValue(selectedStudents(paper),new TypeReference<List<Map<String,Object>>>(){})
                : mapper.participants(id);
        // 作答记录集合。
        Map<String,Map<String,Object>> answers=new LinkedHashMap<>(), scores=new LinkedHashMap<>();
        for(Map<String,Object> item:answerRows) {
            String studentId=text(item.get("studentId"));
            Map<String,Object> answer=answers.computeIfAbsent(studentId,k -> map("studentId",k,"answers",new ArrayList<Map<String,Object>>()));
            entries(answer,"answers").add(map("questionId",item.get("questionId"),"answer",item.get("answer")));
            if(item.get("score")!=null) {
                // 本条作答的得分。
                Map<String,Object> score=scores.computeIfAbsent(studentId,k -> map("studentId",k,"scores",new ArrayList<Map<String,Object>>()));
                entries(score,"scores").add(map("questionId",item.get("questionId"),"score",item.get("score")));
            }
        }
        return Result.success(map("id",paper.getId(),"title",paper.getName(),"classroomId",paper.getClassroomId(),"status",paper.getStatus(),"questions",questions,"generationErrors",questions.stream().filter(q -> !text(q.get("generationError")).isEmpty()).map(q -> map("questionId",q.get("questionId"),"message",q.get("generationError"))).collect(Collectors.toList()),"studentIds",students.stream().map(s -> text(s.get("userId"))).collect(Collectors.toList()),"students",students,"answers",new ArrayList<>(answers.values()),"scores",new ArrayList<>(scores.values())));
    }
    /** 获取该试卷配置的作答学生，兼容旧试卷。 */
    private List<CmClassroomStudent> selectedStudents(AiSimulationPaper paper) {
        List<CmClassroomStudent> all=studentMapper.getStudentsByClassroomId(paper.getClassroomId());
        if(paper.getStudentIdsJson()==null) return all; // 旧试卷默认全班。
        try {
            // 操作期望使用的唯一学生 ID 集合。
            List<String> selected=json.readValue(paper.getStudentIdsJson(),new TypeReference<List<String>>(){});
            // 当前课堂仍然存在的学生 ID。
            Set<String> available=all.stream().map(CmClassroomStudent::getUserId).collect(Collectors.toSet());

            return all.stream().filter(s -> selected.contains(s.getUserId())).collect(Collectors.toList());
        } catch(java.io.IOException e) { throw new IllegalStateException("作答学生配置无法读取",e); }
    }
    /** 获取业务记录中指定键下的明细列表。 */
    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> entries(Map<String,Object> value,String key) { return (List<Map<String,Object>>)value.get(key); }
    /** 检查 AI 操作结果，并提取返回的记录。 */
    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> resultData(Result result) {
        require(result!=null && Integer.valueOf(200).equals(result.getCode()),result==null?"AI服务未返回结果":result.getMsg());
        require(result.getData() instanceof List,"AI返回格式无效");
        return json.convertValue(result.getData(),new TypeReference<List<Map<String,Object>>>(){});
    }
    /** 执行指定试卷阶段并保存结果与状态。 */
    @Override
    public Result execute(Token token, String id, String action, List<String> studentIds) {
        // 通过课堂限制取得的试卷记录。
        AiSimulationPaper paper=paper(token,id);
        String previous, running, next;
        if("generate".equals(action)) {
            require("draft".equals(paper.getStatus()) || "ready".equals(paper.getStatus()),"当前状态不允许重新出题");
            previous=paper.getStatus();running="generating";next="ready";
        }
        else if("answer".equals(action)) { previous="ready";running="answering";next="answered"; }
        else if("judge".equals(action)) { previous="answered";running="grading";next="graded"; }
        else return Result.error("不支持的操作");
        // 本次操作是否执行发布和模拟作答。
        boolean publishing = "answer".equals(action);
        // 操作期望使用的唯一学生 ID 集合。
        Set<String> selected = publishing && studentIds != null ? new LinkedHashSet<>(studentIds) : Collections.emptySet();
        if (publishing) require(!selected.isEmpty(), "请至少选择一名作答学生");
        require(mapper.claim(id,paper.getClassroomId(),previous,running)==1,"当前状态不允许此操作，或已有请求正在执行，请刷新记录");
        try {
            // 当前试卷进入该阶段时的详情。
            Map<String,Object> detail=(Map<String,Object>)detail(token,id).getData();
            // 当前阶段涉及的题目记录。
            List<Map<String,Object>> questions=entries(detail,"questions"), students=entries(detail,"students");
            // 本次 AI 调用返回的结果记录。
            List<Map<String,Object>> output;
            // 允许重新生成的未锁定题目。
            List<Map<String,Object>> pending=questions.stream().filter(q -> !locked(q)).collect(Collectors.toList());
            // 逐题记录的生成失败原因。
            List<Map<String,Object>> generationErrors=new ArrayList<>();
            if("generate".equals(action)) {
                require(!questions.isEmpty(),"请先配置题目");
                require(!pending.isEmpty(),"全部题目已锁定，无需AI出题");
                QuestionGenTestRequest request=new QuestionGenTestRequest();
                request.setCourseId(classroomMapper.getCourseIdByClassroomId(paper.getClassroomId()));
                request.setClassroomId(paper.getClassroomId());
                // 需要发送或校验的出题配置。
                List<QuestionGenTestRequest.QuestionConfig> configs=new ArrayList<>(); int objective=0;
                for(Map<String,Object> q:pending) {
                    // 题型编码。
                    int type=((Number)q.get("type")).intValue(); if(type!=5) objective++;
                    configs.add(new QuestionGenTestRequest.QuestionConfig(text(q.get("questionId")),type,json.convertValue(q.get("selectedKwaIds"),new TypeReference<List<String>>(){}),number(q.get("fullScore")).intValueExact(),"REQUIRE_ALL_IN_ONE_QUESTION"));
                }
                request.setQuestionConfigs(configs);request.setQuestionCount(configs.size());request.setObjectiveQuestionCount(objective);request.setSubjectiveQuestionCount(configs.size()-objective);
                output=resultData(generateQuestions(request));
                require(output.size()==pending.size(),"返回题目数量不完整");
                // 通过校验并可保存的生成结果。
                List<Map<String,Object>> valid=new ArrayList<>();
                for(Map<String,Object> q:pending) {
                    Map<String,Object> item=match(output,"questionId",text(q.get("questionId")));
                    try { validateQuestions(Collections.singletonList(q),Collections.singletonList(item));valid.add(item); }
                    catch(IllegalArgumentException error) { generationErrors.add(map("questionId",q.get("questionId"),"message",("incompatible".equals(item.get("status"))?"无法组合：":"出题失败：")+error.getMessage())); }
                }
                output=valid;
            } else if("answer".equals(action)) {
                require(!questions.isEmpty() && questions.stream().allMatch(AiSimulationServiceImpl::complete),"请先完成所有题干和参考答案");
                students = studentMapper.getStudentsByClassroomId(paper.getClassroomId()).stream()
                        .map(CmClassroomStudent::getUserId).filter(selected::contains).distinct()
                        .map(studentId -> map("userId", studentId)).collect(Collectors.toList());
                require(students.size() == selected.size(), "所选学生不属于当前课堂，请重新选择");
                QuestionAIAnswerRequest request=new QuestionAIAnswerRequest(); request.setClassroomId(paper.getClassroomId()); request.setQuestions(questions);
                request.setStudents(students.stream().map(s -> map("studentId",text(s.get("userId")))).collect(Collectors.toList()));
                output=resultData(simulateStudentAnswers(request)); validateStudents(students,questions,output,"answers");
            } else {
                QuestionAIJudgeRequest request=new QuestionAIJudgeRequest();request.setQuestions(questions);request.setStudents(entries(detail,"answers"));
                output=resultData(gradeStudentAnswers(request));validateStudents(students,questions,output,"scores");
            }
            // AI 调用不占用数据库事务；每一步的结果与状态在同一短事务中提交。
            final List<Map<String,Object>> results=output;
            new TransactionTemplate(transactionManager).execute(transaction -> {
                if (publishing) require(mapper.saveStudents(id, paper.getClassroomId(), encode(selected)) == 1, "作答学生保存失败");
                // 成功写入模拟作答时使用的 UTC 时间。
                LocalDateTime answerTime = "answer".equals(action) ? LocalDateTime.now(ZoneOffset.UTC) : null;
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
                            if("answer".equals(action)) mapper.insertAnswer(map("id",id(),"studentId",student.get("studentId"),"answer",value.get("answer"),"questionId",q.get("id"),"answerTime",answerTime));
                            else require(mapper.updateScore(map("studentId",student.get("studentId"),"score",value.get("score"),"questionId",q.get("id")))==1,"待评分作答不存在或重复");
                        }
                    }
                }
                // 写入成功后提交的试卷状态。
                String savedStatus=next;
                if("generate".equals(action)) savedStatus=mapper.questions(id).stream().allMatch(AiSimulationServiceImpl::complete)?"ready":"draft";
                require(mapper.finish(id,running,savedStatus)==1,"记录状态已变化，保存失败"); return null;
            });
            Result result=detail(token,id);
            ((Map<String,Object>)result.getData()).put("generationErrors",generationErrors);
            return result;
        } catch(Exception e) {
            // 返回给页面的错误说明。
            String message=text(e.getMessage()); if(message.length()>2000) message=message.substring(0,2000);
            mapper.finish(id,running,previous);
            return Result.error(message.isEmpty()?"处理失败，请重试":message);
        }
    }
    /** 按编号查找唯一匹配的返回记录。 */
    private static Map<String,Object> match(List<Map<String,Object>> values,String key,String id) {
        // 与请求编号相符的结果。
        List<Map<String,Object>> matches=values.stream().filter(v -> id.equals(text(v.get(key)))).collect(Collectors.toList());
        require(matches.size()==1,"AI返回编号缺失或重复："+id);return matches.get(0);
    }
    /** 核对 AI 生成结果和题目配置。 */
    private void validateQuestions(List<Map<String,Object>> configs,List<Map<String,Object>> output) {
        require(output.size()==configs.size(),"返回题目数量不完整");
        for(Map<String,Object> q:configs) {
            Map<String,Object> value=match(output,"questionId",text(q.get("questionId")));
            require("success".equals(value.get("status")),text(value.get("reason")).isEmpty()?"题目生成失败":text(value.get("reason")));
            require(!text(value.get("question")).trim().isEmpty() && text(value.get("type")).equals(text(q.get("type"))),"题目内容或题型不符合配置");
            // 本条作答的得分。
            BigDecimal score=number(value.get("score"));require(score.compareTo(number(q.get("fullScore")))==0,"生成题目分值与配置不一致");require(score.compareTo(BigDecimal.ONE)>=0 && score.compareTo(new BigDecimal("100"))<=0,"题目分值无效");
            // 出题结果声明覆盖的 KWA。
            List<String> covered=json.convertValue(value.get("coveredKwaIds"),new TypeReference<List<String>>(){});
            require(covered!=null && covered.containsAll(json.convertValue(q.get("selectedKwaIds"),new TypeReference<List<String>>(){})),"生成题目未覆盖所选KWA");
            require(!(value.get("missingKwaIds") instanceof List) || ((List<?>)value.get("missingKwaIds")).isEmpty(),"生成题目缺少KWA");
        }
    }
    /** 解析并校验整数分值。 */
    private static BigDecimal number(Object value) {
        try { BigDecimal n=new BigDecimal(text(value)); require(n.stripTrailingZeros().scale()<=0,"分值必须为整数");return n; }
        catch(NumberFormatException e) { throw new IllegalArgumentException("评分或分值无效"); }
    }
    /** 核对 AI 返回的学生、题目及作答或评分。 */
    private static void validateStudents(List<Map<String,Object>> students,List<Map<String,Object>> questions,List<Map<String,Object>> output,String field) {
        require(output.size()==students.size(),"返回学生人数不完整");
        for(Map<String,Object> student:students) {
            Map<String,Object> value=match(output,"studentId",text(student.get("userId")));
            require(value.get(field) instanceof List,"学生作答或评分格式无效");
            // 当前阶段返回并准备处理的结果。
            List<Map<String,Object>> results=entries(value,field);require(results.size()==questions.size(),"学生作答或评分不完整");
            for(Map<String,Object> q:questions) {
                Map<String,Object> item=match(results,"questionId",text(q.get("questionId")));
                // 空字符串表示学生未作答；缺失、null 或非字符串仍属于无效结果。
                if("answers".equals(field)) require(item.get("answer") instanceof String,"学生答案必须为字符串，未作答请返回空字符串");
                else { BigDecimal score=number(item.get("score"));require(score.signum()>=0 && score.compareTo(number(q.get("fullScore")))<=0,"学生评分超出题目分值"); }
            }
        }
    }

    /** 提供模拟作答所需的学生 KWA 历史。 */
    @Autowired private StudentKwaHistoryService historyService;
    /** 模型服务的 HTTP 地址。 */
    @Value("${llm.api.url}") private String llmApiUrl;
    /** 模型服务的认证密钥。 */
    @Value("${llm.api.key}") private String llmApiKey;
    /** 出题、作答和判分共同使用的模型配置。 */
    @Value("${llm.api.model:qwen3-235b}") private String llmModel;

    /** 按课程 ID 查询可配置的 KWA。 */
    @Override
    public Result listCourseKwa(String courseId) {
        // 参与本次处理的 KWA 字典记录。
        List<CmKwadict> kwaList =
                kwaMapper.getKwaByCourseId(courseId);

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

    /** 调用出题脚本生成并校验题目。 */
    @Override
    public Result generateQuestions(QuestionGenTestRequest request) {

        // 1. 校验请求
        if (request == null) {
            return Result.error("生成题目参数不能为空");
        }

        // 需要发送或校验的出题配置。
        List<QuestionGenTestRequest.QuestionConfig> configs =
                request.getQuestionConfigs();

        if (configs == null || configs.isEmpty()) {
            return Result.error("题目配置不能为空");
        }

        // 用于验证题号唯一性的集合。
        Set<String> questionIds = new HashSet<>();

        // 配置中的客观题数。
        int objectiveCount = 0;
        // 配置中的主观题数。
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

            // 题型编码。
            Integer type = config.getType();

            if (type == null || type < 1 || type > 5) {
                return Result.error(prefix + "题型必须为1至5");
            }

            if(config.getFullScore()!=null && (config.getFullScore()<1 || config.getFullScore()>100)) {
                return Result.error(prefix + "满分必须为1至100的整数");
            }
            // 本次操作选择的 ID 集合。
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

            // 传给出题脚本的逐题配置。
            List<Map<String, Object>> questionConfigList =
                    new ArrayList<>();

            for (QuestionGenTestRequest.QuestionConfig config : configs) {

                // 去重，保留用户选择顺序
                List<String> selectedIds = new ArrayList<>(
                        new LinkedHashSet<>(config.getSelectedKwaIds())
                );

                // 参与本次处理的 KWA 字典记录。
                List<CmKwadict> kwaList =
                        kwaMapper.getKwaByIds(selectedIds);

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

                // 输出给模型的 KWA 描述列表。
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

                // 一题的模型输入记录。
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

            // 序列化后的出题输入。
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

            // 用于验证生成结果完整性的题号集合。
            Set<String> returnedIds = new HashSet<>();

            for (Map<String, Object> item : results) {
                if (item == null || item.get("questionId") == null) {
                    return Result.error("逐题结果缺少questionId");
                }

                // 当前作答所属题目的标识。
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

                // 文件声明的试卷状态。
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

    /** 按课堂 ID 查询作答学生名单。 */
    @Override
    public List<CmClassroomStudent> listClassroomStudents(String classroomId) {
        if (classroomId == null || classroomId.trim().isEmpty()) {
            throw new IllegalArgumentException("课堂ID不能为空");
        }
        return studentMapper.getStudentsByClassroomId(classroomId);
    }

    /** 结合学生 KWA 历史调用作答脚本。 */
    @Override
    public Result simulateStudentAnswers(QuestionAIAnswerRequest request) {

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

        // 用于区分并发 Python 任务的标识。
        String taskId =
                UUID.randomUUID()
                        .toString()
                        .substring(0,8);



        try{


            /*
             * 构造发送给Python的数据
             */
            // 传给模拟作答脚本的结构化输入。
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
            // 本次 Python 请求的临时输入文件。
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



            // 通过脚本返回的学生作答。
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

    /** 调用判分脚本评阅学生作答。 */
    @Override
    public Result gradeStudentAnswers(QuestionAIJudgeRequest request) {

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

            // 序列化后的判分输入。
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
