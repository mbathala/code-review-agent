package com.adesso.codereviewagent.service;

import com.adesso.codereviewagent.dto.AnalysisResult;
import com.adesso.codereviewagent.dto.CodeIssue;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.kohsuke.github.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class GitHubWebhookService {

    private final CodeAnalysisService analysisService;
    private final ModelContextProtocolService mcpService;
    private final ObjectMapper objectMapper;

    @Value("${github.webhook.secret:}")
    private String webhookSecret;

    @Value("${github.app.token:}")
    private String githubToken;

    /**
     * Enhanced data structure to hold diff position information with full context
     */
    private static class DiffPosition {
        String file;
        int lineNumber;        // Line number in the new file
        int position;          // Position in the diff (required by GitHub API)
        String side;           // "RIGHT" for new lines, "LEFT" for old lines

        public DiffPosition(String file, int lineNumber, int position, String side) {
            this.file = file;
            this.lineNumber = lineNumber;
            this.position = position;
            this.side = side;
        }
    }

    /**
     * Verify GitHub webhook signature for security
     */
    public boolean verifySignature(String signature, String payload) {
        if (webhookSecret == null || webhookSecret.isEmpty()) {
            log.warn("Webhook secret not configured - skipping signature verification");
            return true;
        }

        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKey = new SecretKeySpec(
                    webhookSecret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"
            );
            mac.init(secretKey);

            byte[] hash = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            String expected = "sha256=" + bytesToHex(hash);

            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    signature.getBytes(StandardCharsets.UTF_8)
            );

        } catch (Exception e) {
            log.error("Error verifying webhook signature", e);
            return false;
        }
    }

    /**
     * Handle GitHub Pull Request webhook event
     */
    public void handlePullRequestEvent(Map<String, Object> payload) {
        try {
            String action = (String) payload.get("action");
            log.info("Received PR event with action: {}", action);

            if (!Arrays.asList("opened", "synchronize", "reopened").contains(action)) {
                log.info("Ignoring PR action: {}", action);
                return;
            }

            Map<String, Object> pullRequest = (Map<String, Object>) payload.get("pull_request");
            Map<String, Object> repository = (Map<String, Object>) payload.get("repository");

            String repoFullName = (String) repository.get("full_name");
            int prNumber = ((Number) pullRequest.get("number")).intValue();
            String prTitle = (String) pullRequest.get("title");
            String headSha = (String) ((Map<String, Object>) pullRequest.get("head")).get("sha");

            log.info("Processing PR #{} in {}: {}", prNumber, repoFullName, prTitle);

            // Get changed files from PR
            List<Map<String, String>> changedFiles = getChangedFiles(repoFullName, prNumber);

            if (changedFiles.isEmpty()) {
                log.info("No files to analyze in PR #{}", prNumber);
                return;
            }

            // Analyze the changed files
            AnalysisResult result = analyzeChangedFiles(changedFiles);

            // Post review with inline comments
            postEnhancedPRReview(repoFullName, prNumber, headSha, result);

            // Update commit status
            updateCommitStatus(repoFullName, headSha, result);

            log.info("Successfully processed PR #{} in {}", prNumber, repoFullName);

        } catch (Exception e) {
            log.error("Error processing PR webhook", e);
        }
    }

    /**
     * Get changed files from a Pull Request with their patches
     */
    private List<Map<String, String>> getChangedFiles(String repoFullName, int prNumber) {
        try {
            GitHub github = new GitHubBuilder()
                    .withOAuthToken(githubToken)
                    .build();

            GHRepository repo = github.getRepository(repoFullName);
            GHPullRequest pr = repo.getPullRequest(prNumber);

            List<Map<String, String>> changedFiles = new ArrayList<>();

            for (GHPullRequestFileDetail file : pr.listFiles()) {
                if (isCodeFile(file.getFilename())) {
                    Map<String, String> fileData = new HashMap<>();
                    fileData.put("filename", file.getFilename());
                    fileData.put("status", file.getStatus());
                    fileData.put("patch", file.getPatch());

                    // Fetch file content
                    try {
                        GHContent content = repo.getFileContent(file.getFilename(), pr.getHead().getSha());
                        String fileContent = content.getContent();
                        fileData.put("content", fileContent);
                        fileData.put("encoding", content.getEncoding());

                        log.debug("Fetched content for {} (encoding: {})", file.getFilename(), content.getEncoding());
                    } catch (Exception e) {
                        log.warn("Could not fetch content for {}: {}", file.getFilename(), e.getMessage());
                    }

                    changedFiles.add(fileData);
                }
            }

            log.info("Found {} code files to analyze", changedFiles.size());
            return changedFiles;

        } catch (Exception e) {
            log.error("Error fetching PR files", e);
            return Collections.emptyList();
        }
    }

    /**
     * Analyze changed files using MCP service
     */
    private AnalysisResult analyzeChangedFiles(List<Map<String, String>> changedFiles) {
        Map<String, String> filesToAnalyze = new HashMap<>();

        for (Map<String, String> file : changedFiles) {
            String content = file.get("content");
            String encoding = file.getOrDefault("encoding", "base64");

            if (content != null && !content.isEmpty()) {
                try {
                    String decodedContent;

                    if ("base64".equalsIgnoreCase(encoding)) {
                        String cleanedContent = content.replaceAll("\\s+", "");
                        try {
                            byte[] decodedBytes = Base64.getDecoder().decode(cleanedContent);
                            decodedContent = new String(decodedBytes, StandardCharsets.UTF_8);
                            log.debug("Successfully decoded base64 content for {}", file.get("filename"));
                        } catch (IllegalArgumentException e) {
                            log.warn("Base64 decode failed for {}, treating as plain text", file.get("filename"));
                            decodedContent = content;
                        }
                    } else {
                        decodedContent = content;
                        log.debug("Content already decoded for {}", file.get("filename"));
                    }

                    filesToAnalyze.put(file.get("filename"), decodedContent);

                } catch (Exception e) {
                    log.error("Error processing content for {}: {}", file.get("filename"), e.getMessage());
                }
            }
        }

        if (filesToAnalyze.isEmpty()) {
            log.warn("No files to analyze after processing");
            return createEmptyResult(changedFiles.size());
        }

        // Use MCP to analyze files
        String aiResponse = mcpService.analyzeMultipleFiles(filesToAnalyze);

        // Parse AI response into AnalysisResult
        return parseAnalysisResult(aiResponse, filesToAnalyze.size());
    }

    /**
     * FIXED: Parse PR diff to create accurate line-to-position mapping
     */
    private Map<String, Map<Integer, DiffPosition>> parsePRDiff(GHPullRequest pr) {
        Map<String, Map<Integer, DiffPosition>> diffMap = new HashMap<>();

        try {
            for (GHPullRequestFileDetail file : pr.listFiles()) {
                String patch = file.getPatch();
                if (patch == null || patch.isEmpty()) {
                    log.debug("No patch for file: {}", file.getFilename());
                    continue;
                }

                Map<Integer, DiffPosition> lineMap = parseDiffPatch(file.getFilename(), patch);
                if (!lineMap.isEmpty()) {
                    diffMap.put(file.getFilename(), lineMap);
                    log.debug("Mapped {} lines for {}", lineMap.size(), file.getFilename());
                }
            }

            log.info("Parsed diff for {} files with line mappings", diffMap.size());

        } catch (Exception e) {
            log.error("Error parsing PR diff", e);
        }

        return diffMap;
    }

    /**
     * FIXED: Parse individual file diff patch with accurate position tracking
     */
    private Map<Integer, DiffPosition> parseDiffPatch(String filename, String patch) {
        Map<Integer, DiffPosition> lineMap = new HashMap<>();

        try {
            String[] lines = patch.split("\n");
            int rightLineNumber = 0;
            int position = 0;

            // Pattern to match diff hunk header: @@ -oldStart,oldCount +newStart,newCount @@
            Pattern hunkPattern = Pattern.compile("^@@\\s+-\\d+(?:,\\d+)?\\s+\\+(\\d+)(?:,\\d+)?\\s+@@");

            for (String line : lines) {
                position++;

                Matcher hunkMatcher = hunkPattern.matcher(line);
                if (hunkMatcher.find()) {
                    // New hunk starts - reset line counter
                    rightLineNumber = Integer.parseInt(hunkMatcher.group(1));
                    log.trace("New hunk starting at line {} for {}", rightLineNumber, filename);
                    continue;
                }

                // Process diff lines
                if (line.startsWith("+")) {
                    // Added line - this is where we can comment
                    lineMap.put(rightLineNumber, new DiffPosition(filename, rightLineNumber, position, "RIGHT"));
                    log.trace("Mapped line {} to position {} in {}", rightLineNumber, position, filename);
                    rightLineNumber++;
                } else if (line.startsWith("-")) {
                    // Deleted line - don't increment line number
                    continue;
                } else if (line.startsWith(" ")) {
                    // Context line - increment line number but don't map
                    rightLineNumber++;
                } else if (line.startsWith("\\")) {
                    // "\ No newline at end of file" - ignore
                    continue;
                }
            }

            log.debug("Successfully parsed {} commentable positions for {}", lineMap.size(), filename);

        } catch (Exception e) {
            log.error("Error parsing diff patch for {}: {}", filename, e.getMessage(), e);
        }

        return lineMap;
    }

    /**
     * FIXED: Post enhanced PR review with proper inline comments and suggestions
     */
    private void postEnhancedPRReview(String repoFullName, int prNumber, String commitSha, AnalysisResult result) {
        try {
            GitHub github = new GitHubBuilder()
                    .withOAuthToken(githubToken)
                    .build();

            GHRepository repo = github.getRepository(repoFullName);
            GHPullRequest pr = repo.getPullRequest(prNumber);

            // Get PR author and current user
            String prAuthor = pr.getUser().getLogin();
            String currentUser = github.getMyself().getLogin();

            log.info("PR author: {}, Bot user: {}", prAuthor, currentUser);

            // Parse diff to get accurate line positions
            Map<String, Map<Integer, DiffPosition>> diffMap = parsePRDiff(pr);

            // Create main review body
            String reviewBody = formatEnhancedReviewComment(result, diffMap);

            // Determine review event
            GHPullRequestReviewEvent event = determineReviewEvent(result, prAuthor, currentUser);

            // Build review with inline comments
            GHPullRequestReviewBuilder reviewBuilder = pr.createReview()
                    .body(reviewBody)
                    .event(event);

            // Add inline comments with suggestions
            int successCount = 0;
            int failureCount = 0;

            for (CodeIssue issue : result.getIssues()) {
                Map<Integer, DiffPosition> fileLineMap = diffMap.get(issue.getFile());

                if (fileLineMap == null) {
                    log.debug("File {} not in PR diff, skipping inline comment", issue.getFile());
                    failureCount++;
                    continue;
                }

                DiffPosition diffPos = fileLineMap.get(issue.getLine());

                if (diffPos == null) {
                    log.debug("Line {} in {} not in PR diff (unchanged line), skipping",
                            issue.getLine(), issue.getFile());
                    failureCount++;
                    continue;
                }

                try {
                    String inlineComment = formatInlineCommentWithSuggestion(issue);

                    // Add comment at exact diff position
                    reviewBuilder.comment(
                            inlineComment,
                            issue.getFile(),
                            diffPos.position
                    );

                    successCount++;
                    log.debug("✅ Added inline comment for {}:{} at position {}",
                            issue.getFile(), issue.getLine(), diffPos.position);

                } catch (Exception e) {
                    log.error("❌ Failed to add inline comment for {}:{}: {}",
                            issue.getFile(), issue.getLine(), e.getMessage());
                    failureCount++;
                }
            }

            // Submit the review
            try {
                reviewBuilder.create();
                log.info("✅ Successfully posted review on PR #{}: {} inline comments added, {} skipped",
                        prNumber, successCount, failureCount);
            } catch (Exception e) {
                log.error("❌ Review submission failed: {}", e.getMessage(), e);
                // Fallback: post as regular comment
                try {
                    pr.comment(reviewBody);
                    log.info("Posted fallback summary comment on PR #{}", prNumber);
                } catch (Exception fallbackError) {
                    log.error("Fallback comment also failed: {}", fallbackError.getMessage());
                }
            }

        } catch (Exception e) {
            log.error("Error posting enhanced PR review", e);
        }
    }

    /**
     * FIXED: Format inline comment with GitHub suggestion block
     */
    private String formatInlineCommentWithSuggestion(CodeIssue issue) {
        StringBuilder comment = new StringBuilder();

        String emoji = getSeverityEmoji(issue.getSeverity());

        // Header with severity and category
        comment.append(String.format("## %s %s\n\n", emoji, issue.getTitle()));
        comment.append(String.format("**Severity:** `%s` | **Category:** `%s`\n\n",
                issue.getSeverity().toUpperCase(), issue.getCategory()));

        // Problem description
        comment.append("### 📋 Problem\n");
        comment.append(issue.getDescription()).append("\n\n");

        // Show current problematic code
        if (issue.getCode() != null && !issue.getCode().isEmpty()) {
            comment.append("### ❌ Current Code\n");
            comment.append("```java\n");
            comment.append(issue.getCode().trim());
            comment.append("\n```\n\n");
        }

        // GitHub suggestion block (enables "Commit suggestion" button)
        if (issue.getFixedCode() != null && !issue.getFixedCode().isEmpty()) {
            comment.append("### ✅ Suggested Fix\n\n");

            if (issue.getSuggestion() != null && !issue.getSuggestion().isEmpty()) {
                comment.append(issue.getSuggestion()).append("\n\n");
            }

            // Use GitHub's suggestion syntax
            comment.append("```suggestion\n");
            comment.append(issue.getFixedCode().trim());
            comment.append("\n```\n\n");

            comment.append("💡 **Click \"Commit suggestion\" above to apply this fix automatically**");
        } else if (issue.getSuggestion() != null && !issue.getSuggestion().isEmpty()) {
            comment.append("### 💡 Recommendation\n");
            comment.append(issue.getSuggestion());
        }

        return comment.toString();
    }

    /**
     * FIXED: Enhanced main review comment with better formatting
     */
    private String formatEnhancedReviewComment(AnalysisResult result, Map<String, Map<Integer, DiffPosition>> diffMap) {
        StringBuilder comment = new StringBuilder();

        comment.append("## 🤖 AI Code Review Summary\n\n");

        Map<String, Object> summary = result.getSummary();
        int qualityScore = (int) summary.get("codeQualityScore");

        // Quality score visualization
        String scoreBar = getScoreBar(qualityScore);
        String scoreEmoji = qualityScore >= 80 ? "🟢" : qualityScore >= 60 ? "🟡" : "🔴";

        comment.append("### 📊 Code Quality Score\n\n");
        comment.append(String.format("%s **%d/100** %s\n\n", scoreEmoji, qualityScore, scoreBar));

        // Summary statistics table
        comment.append("| Metric | Count |\n");
        comment.append("|--------|-------|\n");
        comment.append(String.format("| 📁 Files Analyzed | %d |\n", summary.get("filesAnalyzed")));
        comment.append(String.format("| 🔍 Total Issues | %d |\n", summary.get("totalIssues")));
        comment.append(String.format("| 🔴 Critical | %d |\n", summary.get("critical")));
        comment.append(String.format("| 🟠 High | %d |\n", summary.get("high")));
        comment.append(String.format("| 🟡 Medium | %d |\n", summary.get("medium")));
        comment.append(String.format("| 🔵 Low | %d |\n\n", summary.get("low")));

        // Count inline vs summary issues
        long inlineIssues = result.getIssues().stream()
                .filter(issue -> {
                    Map<Integer, DiffPosition> fileMap = diffMap.get(issue.getFile());
                    return fileMap != null && fileMap.containsKey(issue.getLine());
                })
                .count();

        long summaryIssues = result.getIssues().size() - inlineIssues;

        if (inlineIssues > 0) {
            comment.append(String.format("💬 **%d issues** have inline comments with suggested fixes on specific lines below\n\n", inlineIssues));
        }

        if (summaryIssues > 0) {
            comment.append(String.format("📝 **%d issues** are in unchanged lines (listed below for reference)\n\n", summaryIssues));

            comment.append("<details>\n");
            comment.append("<summary>📋 View issues in unchanged lines</summary>\n\n");

            for (CodeIssue issue : result.getIssues()) {
                Map<Integer, DiffPosition> fileMap = diffMap.get(issue.getFile());
                boolean hasInlineComment = fileMap != null && fileMap.containsKey(issue.getLine());

                if (!hasInlineComment) {
                    String emoji = getSeverityEmoji(issue.getSeverity());
                    comment.append(String.format("- %s **%s** (`%s`) in `%s:%d`\n",
                            emoji, issue.getTitle(), issue.getSeverity(), issue.getFile(), issue.getLine()));
                    comment.append(String.format("  - %s\n", issue.getDescription()));
                }
            }

            comment.append("\n</details>\n\n");
        }

        // Action items
        int critical = (int) summary.get("critical");
        int high = (int) summary.get("high");

        if (critical > 0 || high > 0) {
            comment.append("### ⚠️ Action Required\n\n");
            if (critical > 0) {
                comment.append(String.format("- 🔴 **%d critical** security/stability issues require immediate attention\n", critical));
            }
            if (high > 0) {
                comment.append(String.format("- 🟠 **%d high-priority** issues should be addressed before merging\n", high));
            }
            comment.append("\n");
        } else if (qualityScore >= 90) {
            comment.append("### ✨ Excellent Work!\n\n");
            comment.append("The code quality is excellent with no critical or high-priority issues.\n\n");
        }

        comment.append("---\n");
        comment.append(String.format("*🤖 Powered by AI Code Reviewer | Generated at %s*\n", new Date()));

        return comment.toString();
    }

    /**
     * Helper: Generate visual score bar
     */
    private String getScoreBar(int score) {
        int filled = score / 10;
        int empty = 10 - filled;
        return "█".repeat(Math.max(0, filled)) + "░".repeat(Math.max(0, empty));
    }

    /**
     * FIXED: Determine review event considering self-approval restriction
     */
    private GHPullRequestReviewEvent determineReviewEvent(AnalysisResult result, String prAuthor, String botUser) {
        Map<String, Object> summary = result.getSummary();
        int critical = (int) summary.getOrDefault("critical", 0);
        int high = (int) summary.getOrDefault("high", 0);

        // Determine base event
        GHPullRequestReviewEvent event;
        if (critical > 0) {
            event = GHPullRequestReviewEvent.REQUEST_CHANGES;
        } else if (high > 0) {
            event = GHPullRequestReviewEvent.COMMENT;
        } else {
            event = GHPullRequestReviewEvent.APPROVE;
        }

        // Cannot approve own PR
        if (prAuthor.equalsIgnoreCase(botUser) && event == GHPullRequestReviewEvent.APPROVE) {
            log.info("Cannot approve own PR - changing to COMMENT");
            event = GHPullRequestReviewEvent.COMMENT;
        }

        return event;
    }

    /**
     * Update commit status on GitHub
     */
    private void updateCommitStatus(String repoFullName, String sha, AnalysisResult result) {
        try {
            GitHub github = new GitHubBuilder()
                    .withOAuthToken(githubToken)
                    .build();

            GHRepository repo = github.getRepository(repoFullName);

            Map<String, Object> summary = result.getSummary();
            int critical = (int) summary.getOrDefault("critical", 0);
            int high = (int) summary.getOrDefault("high", 0);
            int qualityScore = (int) summary.getOrDefault("codeQualityScore", 0);

            GHCommitState state;
            String description;

            if (critical > 0) {
                state = GHCommitState.FAILURE;
                description = String.format("❌ %d critical issues found", critical);
            } else if (high > 0) {
                state = GHCommitState.ERROR;
                description = String.format("⚠️ %d high priority issues found", high);
            } else if (qualityScore < 70) {
                state = GHCommitState.PENDING;
                description = String.format("📊 Code quality: %d/100 - needs improvement", qualityScore);
            } else {
                state = GHCommitState.SUCCESS;
                description = String.format("✅ Code quality: %d/100", qualityScore);
            }

            repo.createCommitStatus(sha, state, null, description, "AI Code Review");

            log.info("Updated commit status for {}: {} - {}", sha, state, description);

        } catch (Exception e) {
            log.error("Error updating commit status", e);
        }
    }

    // ========== Helper Methods ==========

    private boolean isCodeFile(String filename) {
        String[] extensions = {".java", ".js", ".ts", ".py", ".go", ".rb", ".php", ".cs", ".cpp", ".c", ".h"};
        String lowerFilename = filename.toLowerCase();
        return Arrays.stream(extensions).anyMatch(lowerFilename::endsWith);
    }

    private String getSeverityEmoji(String severity) {
        return switch (severity.toLowerCase()) {
            case "critical" -> "🔴";
            case "high" -> "🟠";
            case "medium" -> "🟡";
            case "low" -> "🔵";
            default -> "ℹ️";
        };
    }

    private String bytesToHex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) {
            result.append(String.format("%02x", b));
        }
        return result.toString();
    }

    private AnalysisResult parseAnalysisResult(String aiResponse, int fileCount) {
        try {
            String json = extractJSON(aiResponse);
            Map<String, Object> data = objectMapper.readValue(json, Map.class);

            AnalysisResult result = new AnalysisResult();
            result.setFilesAnalyzed(fileCount);

            List<CodeIssue> issues = parseIssues((List<Map<String, Object>>) data.get("issues"));
            result.setIssues(issues);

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
            return createEmptyResult(fileCount);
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

    private AnalysisResult createEmptyResult(int fileCount) {
        AnalysisResult result = new AnalysisResult();
        result.setFilesAnalyzed(fileCount);
        result.setIssues(new ArrayList<>());
        result.setSummary(Map.of(
                "totalIssues", 0,
                "critical", 0,
                "high", 0,
                "medium", 0,
                "low", 0,
                "filesAnalyzed", fileCount,
                "codeQualityScore", 100
        ));
        return result;
    }
}
