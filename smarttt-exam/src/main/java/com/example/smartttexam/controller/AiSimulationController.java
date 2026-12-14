package com.example.smartttexam.controller;

import com.example.smartttexam.Utils.CommonFunctions;
import com.example.smartttexam.dto.*;
import com.example.smartttexam.service.AiSimulationService;
import io.swagger.annotations.Api;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import java.util.List;
import javax.servlet.http.HttpServletRequest;

@Api(tags = "AI模拟试卷记录")
@RestController
@RequestMapping("/exam/ai-simulations")
public class AiSimulationController {
    @Autowired
    private AiSimulationService simulationService;

    @ExceptionHandler(IllegalArgumentException.class)
    public Result invalidRequest(IllegalArgumentException error) {
        return Result.error(error.getMessage());
    }

    // 与 MetaController 一致，解析并验签 Token；业务层限定 Token 当前课堂。
    @GetMapping
    public Result list(HttpServletRequest http, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size, @RequestParam(defaultValue="") String keyword, @RequestParam(defaultValue="") String status) {
        return simulationService.list(CommonFunctions.getToken(http), page, size, keyword, status);
    }
    @PostMapping(value = "/dataset-import", consumes = "multipart/form-data")
    public Result importDataset(HttpServletRequest http,
                                @RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
        return simulationService.importDataset(CommonFunctions.getToken(http), file);
    }

    @PostMapping("/dataset-export")
    public ResponseEntity<byte[]> exportDataset(HttpServletRequest http, @RequestBody List<String> ids) {
        byte[] csv = simulationService.exportDataset(CommonFunctions.getToken(http), ids);
        return ResponseEntity.ok()
                .header("Content-Type", "text/csv; charset=UTF-8")
                .header("Content-Disposition", "attachment; filename=ai-simulation-dataset.csv")
                .header("Cache-Control", "no-store")
                .body(csv);
    }

    @PostMapping
    public Result create(HttpServletRequest http, @RequestBody AiSimulationCreateRequest request) {
        return simulationService.create(CommonFunctions.getToken(http), request);
    }
    @PutMapping("/{id}/questions")
    public Result saveQuestions(HttpServletRequest http, @PathVariable String id, @RequestBody AiSimulationQuestionRequest request) {
        return simulationService.saveQuestions(CommonFunctions.getToken(http), id, request);
    }
    @DeleteMapping("/{id}")
    public Result delete(HttpServletRequest http, @PathVariable String id) {
        return simulationService.delete(CommonFunctions.getToken(http), id);
    }
    @GetMapping("/{id}")
    public Result detail(HttpServletRequest http, @PathVariable String id) {
        return simulationService.detail(CommonFunctions.getToken(http), id);
    }
    @PostMapping("/{id}/{action:generate|answer|judge}")
    public Result execute(HttpServletRequest http, @PathVariable String id, @PathVariable String action, @RequestBody(required = false) List<String> studentIds) {
        return simulationService.execute(CommonFunctions.getToken(http), id, action, studentIds);
    }
}
