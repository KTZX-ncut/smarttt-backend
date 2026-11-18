package com.example.smartttexam.service.Impl;
import com.example.smartttexam.dto.*;
import com.example.smartttexam.mapper.QuestionTypeMapper;
import com.example.smartttexam.mapper.StMenusMapper;
import com.example.smartttexam.service.QuestionTypeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
@Service
public class QuestionTypeServiceImpl implements QuestionTypeService {
    @Autowired private QuestionTypeMapper mapper;
    @Autowired private StMenusMapper menus;
    private void require(boolean ok,String message) { if(!ok) throw new IllegalArgumentException(message); }
    // 课程/课堂均以已验签 Token 的 obsid 为作用域，不接受前端另传范围。
    private String scope(Token token,String type) {
        require(token!=null && token.getObsid()!=null,"请重新登录并选择课程或课堂");
        require("course".equals(type)||"classroom".equals(type),"题型范围无效");
        int count="course".equals(type)?mapper.courseExists(token.getObsid()):mapper.classroomExists(token.getObsid());
        require(count==1,"当前课程或课堂不存在，请重新选择");
        return token.getObsid();
    }
    private String access(Token token,String type) {
        scope(token,type);
        String menu="course".equals(type)?"531500340-5d318e20-3c58-4944-b7ac-c29e26df5ac0":"531500340-50b321e8-2886-4b99-a921-cbb5baacf1ac";
        List<String> values=menus.getStatueInRoleUser(token.getRoleid(),menu);
        if(values.size()!=1) return "none";
        if("1".equals(values.get(0))) return "write";
        if("2".equals(values.get(0))) return "read";
        return "none";
    }
    @Override public Result privilege(Token token,String type) { return Result.success(access(token,type)); }
    @Override public Result list(Token token,String type) {
        require(!"none".equals(access(token,type)),"无访问权限");
        return Result.success(mapper.list(type,token.getObsid()));
    }
    @Override @Transactional(rollbackFor=Exception.class)
    public Result save(Token token,String type,List<QuestionTypeSetting> settings) {
        require("write".equals(access(token,type)),"无修改权限");
        require(settings!=null && !settings.isEmpty() && settings.size()<=100,"题型配置不能为空且不能超过100项");
        Map<String,QuestionTypeSetting> allowed=new HashMap<>();
        for(QuestionTypeSetting row:mapper.list(type,token.getObsid())) allowed.put(row.getQueTypeId(),row);
        Set<String> seen=new HashSet<>();
        for(QuestionTypeSetting row:settings) {
            require(row!=null && allowed.containsKey(row.getQueTypeId()),"包含无效题型");
            require(seen.add(row.getQueTypeId()),"题型不能重复");
            require(row.getStatus()!=null && (row.getStatus()==0 || row.getStatus()==1),"题型状态只能为0或1");
            row.setName(allowed.get(row.getQueTypeId()).getName());
        }
        for(QuestionTypeSetting row:settings) mapper.save(type,token.getObsid(),row);
        return Result.success();
    }
}