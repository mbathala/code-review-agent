package com.adesso.codereviewagent.dto;

import lombok.Data;
import java.util.List;
import java.util.Map;

@Data
public class AnalysisResult {
    private int filesAnalyzed;
    private List<CodeIssue> issues;
    private Map<String, Object> summary;
    private List<Map<String, Object>> refactoringSuggestions;
}
