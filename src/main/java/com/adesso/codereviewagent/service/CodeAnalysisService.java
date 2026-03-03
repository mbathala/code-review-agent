package com.adesso.codereviewagent.service;

import com.adesso.codereviewagent.dto.AnalysisRequest;
import com.adesso.codereviewagent.dto.AnalysisResult;
import com.adesso.codereviewagent.dto.CodeIssue;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class CodeAnalysisService {

    private final ModelContextProtocolService mcpService;
    private final ObjectMapper objectMapper;

    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of(
            ".java", ".js", ".ts", ".py", ".go", ".rb", ".php", ".cs", ".cpp", ".c", ".h"
    );

    public AnalysisResult analyzeFiles(List<MultipartFile> files) {
        Map<String, String> fileContents = new HashMap<>();

        for (MultipartFile file : files) {
            if (!isSupported(file.getOriginalFilename())) {
                log.warn("Unsupported file type: {}", file.getOriginalFilename());
                continue;
            }

            try {
                String content = new String(file.getBytes(), StandardCharsets.UTF_8);
                fileContents.put(file.getOriginalFilename(), content);
            } catch (IOException e) {
                log.error("Error reading file: {}", file.getOriginalFilename(), e);
            }
        }

        String aiResponse = mcpService.analyzeMultipleFiles(fileContents);

        return parseAIResponse(aiResponse, fileContents.size());
    }

    public AnalysisResult analyzeSingleFile(String code, String filename) {
        String language = getLanguageFromFilename(filename);
        String aiResponse = mcpService.analyzeCode(code, filename, language);

        return parseAIResponse(aiResponse, 1);
    }

    public AnalysisResult analyzeRepository(Map<String, String> fileContents) {
        // This logic is essentially what was inside analyzeFiles after the map creation.

        // 1. Call the ModelContextProtocolService
        String aiResponse = mcpService.analyzeMultipleFiles(fileContents);

        // 2. Parse the response (this is where the error currently occurs)
        return parseAIResponse(aiResponse, 1);
    }

    private AnalysisResult parseAIResponse(String response, int fileCount) {
        try {
            // Extract JSON from markdown if present
            String jsonResponse = extractJSON(response);

            Map<String, Object> data = objectMapper.readValue(jsonResponse, Map.class);

            AnalysisResult result = new AnalysisResult();
            result.setFilesAnalyzed(fileCount);

            List<CodeIssue> issues = parseIssues((List<Map<String, Object>>) data.get("issues"));
            result.setIssues(issues);

            // Calculate summary
            Map<String, Integer> severityCounts = issues.stream()
                    .collect(Collectors.groupingBy(
                            CodeIssue::getSeverity,
                            Collectors.collectingAndThen(Collectors.counting(), Long::intValue)
                    ));

            result.setSummary(Map.of(
                    "totalIssues", issues.size(),
                    "critical", severityCounts.getOrDefault("critical", 0),
                    "high", severityCounts.getOrDefault("high", 0),
                    "medium", severityCounts.getOrDefault("medium", 0),
                    "low", severityCounts.getOrDefault("low", 0),
                    "filesAnalyzed", fileCount,
                    "codeQualityScore", calculateQualityScore(severityCounts, issues.size())
            ));

            if (data.containsKey("refactoringSuggestions")) {
                result.setRefactoringSuggestions(
                        (List<Map<String, Object>>) data.get("refactoringSuggestions")
                );
            }

            return result;

        } catch (Exception e) {
            log.error("Error parsing AI response", e);
            return createFallbackResult(fileCount);
        }
    }

    private List<CodeIssue> parseIssues(List<Map<String, Object>> issuesData) {
        if (issuesData == null) return new ArrayList<>();

        return issuesData.stream()
                .map(data -> {
                    CodeIssue issue = new CodeIssue();
                    issue.setId(UUID.randomUUID().toString());
                    issue.setSeverity((String) data.get("severity"));
                    issue.setTitle((String) data.get("title"));
                    issue.setDescription((String) data.get("description"));
                    issue.setFile((String) data.get("file"));
                    issue.setLine(((Number) data.getOrDefault("line", 0)).intValue());
                    issue.setCode((String) data.get("code"));
                    issue.setFixedCode((String) data.get("fixedCode"));
                    issue.setSuggestion((String) data.get("suggestion"));
                    issue.setCategory((String) data.get("category"));
                    return issue;
                })
                .collect(Collectors.toList());
    }

    private String extractJSON(String response) {
        // Remove markdown code blocks if present
        response = response.trim();
        if (response.startsWith("```json")) {
            response = response.substring(7);
        } else if (response.startsWith("```")) {
            response = response.substring(3);
        }

        if (response.endsWith("```")) {
            response = response.substring(0, response.length() - 3);
        }

        return response.trim();
    }

    private int calculateQualityScore(Map<String, Integer> severityCounts, int totalIssues) {
        if (totalIssues == 0) return 100;

        int deduction = severityCounts.getOrDefault("critical", 0) * 20 +
                severityCounts.getOrDefault("high", 0) * 10 +
                severityCounts.getOrDefault("medium", 0) * 5 +
                severityCounts.getOrDefault("low", 0) * 2;

        return Math.max(0, 100 - deduction);
    }

    private boolean isSupported(String filename) {
        return SUPPORTED_EXTENSIONS.stream()
                .anyMatch(ext -> filename.toLowerCase().endsWith(ext));
    }

    private String getLanguageFromFilename(String filename) {
        String extension = filename.substring(filename.lastIndexOf('.'));
        return switch (extension.toLowerCase()) {
            case ".java" -> "Java";
            case ".js" -> "JavaScript";
            case ".ts" -> "TypeScript";
            case ".py" -> "Python";
            case ".go" -> "Go";
            case ".rb" -> "Ruby";
            case ".php" -> "PHP";
            case ".cs" -> "C#";
            case ".cpp", ".cc" -> "C++";
            case ".c" -> "C";
            case ".h" -> "C/C++ Header";
            default -> "Unknown";
        };
    }

    private AnalysisResult createFallbackResult(int fileCount) {
        AnalysisResult result = new AnalysisResult();
        result.setFilesAnalyzed(fileCount);
        result.setIssues(new ArrayList<>());
        result.setSummary(Map.of(
                "totalIssues", 0,
                "filesAnalyzed", fileCount,
                "codeQualityScore", 100
        ));
        return result;
    }
}
