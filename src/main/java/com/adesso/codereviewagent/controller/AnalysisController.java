package com.adesso.codereviewagent.controller;

import com.adesso.codereviewagent.dto.AnalysisResult;
import com.adesso.codereviewagent.dto.RepositoryConfig;
import com.adesso.codereviewagent.service.CodeAnalysisService;
import com.adesso.codereviewagent.service.RepositoryIntegrationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/analyze")
@RequiredArgsConstructor
public class AnalysisController {

    private final CodeAnalysisService analysisService;
    private final RepositoryIntegrationService repoService;

    @PostMapping("/files")
    public ResponseEntity<AnalysisResult> analyzeFiles(
            @RequestParam("files") List<MultipartFile> files) {

        log.info("Received {} files for analysis", files.size());

        AnalysisResult result = analysisService.analyzeFiles(files);

        return ResponseEntity.ok(result);
    }

//    @PostMapping("/repository")
//    public ResponseEntity<AnalysisResult> analyzeRepository(
//            @RequestBody RepositoryConfig config) {
//
//        log.info("Analyzing repository: {}", config.getUrl());
//
//        Map<String, String> files = repoService.cloneAndAnalyzeRepository(config);
//
//        // Convert map to MultipartFile list for analysis
//        // In production, optimize this
//        AnalysisResult result = analysisService.analyzeFiles(
//                convertToMultipartFiles(files)
//        );
//
//        return ResponseEntity.ok(result);
//    }

    @PostMapping("/code")
    public ResponseEntity<AnalysisResult> analyzeCodeSnippet(
            @RequestBody Map<String, String> request) {

        String code = request.get("code");
        String filename = request.getOrDefault("filename", "snippet.java");

        AnalysisResult result = analysisService.analyzeSingleFile(code, filename);

        return ResponseEntity.ok(result);
    }

    @PostMapping("/repository")
    public ResponseEntity<AnalysisResult> analyzeRepository(
            @RequestBody RepositoryConfig config) {

        log.info("Analyzing repository: {}", config.getUrl());

        // 1. Get the map directly from the repo service
        Map<String, String> files = repoService.cloneAndAnalyzeRepository(config);

        // 2. Pass the map directly to the new analysis method
        AnalysisResult result = analysisService.analyzeRepository(files);

        return ResponseEntity.ok(result);
    }

    private List<MultipartFile> convertToMultipartFiles(Map<String, String> files) {
        // Implementation for converting map to MultipartFile list
        return List.of();
    }
}
