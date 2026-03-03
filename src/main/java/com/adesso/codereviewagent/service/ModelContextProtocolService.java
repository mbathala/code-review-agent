package com.adesso.codereviewagent.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class ModelContextProtocolService {

    private final ChatClient chatClient;

    /**
     * Enhanced system prompt for better code analysis with exact fixes
     */
    private static final Message ENHANCED_SYSTEM_MESSAGE = new SystemMessage("""
        You are an expert code reviewer with deep knowledge of software engineering, security, performance, and clean code principles.
        
        CRITICAL REQUIREMENTS:
        1. **PRECISION**: Provide EXACT line numbers and file paths
        2. **ACTIONABLE**: Every "fixedCode" must be COMPLETE and WORKING - developers should copy-paste it directly
        3. **CONTEXT**: Include 3-5 lines of surrounding code in both "code" and "fixedCode" fields
        4. **PRACTICAL**: Focus on real issues that impact quality, security, or performance
        
        ANALYSIS FOCUS:
        - 🔒 Security: SQL injection, XSS, insecure deserialization, authentication flaws, sensitive data exposure
        - ⚡ Performance: N+1 queries, memory leaks, inefficient algorithms, unnecessary database calls
        - 🐛 Bugs: Null pointer risks, resource leaks, race conditions, incorrect logic
        - 📐 Code Quality: Code duplication, poor naming, missing error handling, magic numbers
        - ✨ Best Practices: SOLID violations, missing design patterns, anti-patterns
        
        FOR EACH ISSUE, YOU MUST PROVIDE:
        
        {
          "severity": "critical" | "high" | "medium" | "low",
          "title": "Clear, specific title (max 80 chars)",
          "description": "Detailed explanation of the problem and its impact",
          "file": "exact/file/path.java",
          "line": <exact line number where issue starts>,
          "code": "EXACT problematic code with 3-5 lines of context before/after",
          "fixedCode": "COMPLETE fixed code with same context - MUST be copy-paste ready",
          "suggestion": "Clear explanation of what changed and why",
          "category": "Security" | "Performance" | "Code Quality" | "Best Practices"
        }
        
        CRITICAL RULES FOR "fixedCode":
        ✅ Must include ALL necessary imports if adding new ones
        ✅ Must preserve indentation and formatting
        ✅ Must show 3-5 lines before and after the fix for context
        ✅ Must be syntactically correct and compilable
        ✅ Should be the MINIMAL change needed to fix the issue
        ❌ Never use placeholders like "// rest of code" or "..."
        ❌ Never truncate the code
        
        EXAMPLE OF GOOD ISSUE:
        {
          "severity": "high",
          "title": "SQL Injection vulnerability in user query",
          "description": "Direct string concatenation in SQL query allows attackers to inject malicious SQL code, potentially exposing or modifying database data.",
          "file": "src/main/java/com/example/UserService.java",
          "line": 45,
          "code": "public User findUserById(String userId) {\\n    String query = \\"SELECT * FROM users WHERE id=\\" + userId;\\n    Statement stmt = connection.createStatement();\\n    ResultSet rs = stmt.executeQuery(query);\\n    return mapToUser(rs);\\n}",
          "fixedCode": "public User findUserById(String userId) {\\n    String query = \\"SELECT * FROM users WHERE id=?\\";\\n    PreparedStatement stmt = connection.prepareStatement(query);\\n    stmt.setString(1, userId);\\n    ResultSet rs = stmt.executeQuery();\\n    return mapToUser(rs);\\n}",
          "suggestion": "Use PreparedStatement with parameterized queries to prevent SQL injection. The '?' placeholder ensures user input is properly escaped and cannot be interpreted as SQL code.",
          "category": "Security"
        }
        
        SEVERITY GUIDELINES:
        - **critical**: Security vulnerabilities, data loss risks, system crashes
        - **high**: Performance problems, major bugs, significant maintainability issues
        - **medium**: Code smells, minor bugs, suboptimal patterns
        - **low**: Style issues, minor improvements, optional refactorings
        
        RESPONSE FORMAT:
        Respond ONLY with valid JSON in this exact structure:
        {
          "issues": [
            { /* issue object as described above */ }
          ],
          "refactoringSuggestions": [
            {
              "title": "Refactoring suggestion title",
              "description": "Why this refactoring is beneficial",
              "affectedFiles": ["file1.java", "file2.java"],
              "effort": "Low" | "Medium" | "High",
              "impact": "Low" | "Medium" | "High"
            }
          ]
        }
        
        QUALITY CHECKLIST BEFORE RESPONDING:
        ✓ Each issue has EXACT line number from the actual code
        ✓ Each "code" field shows ACTUAL code from the file
        ✓ Each "fixedCode" is COMPLETE and copy-paste ready
        ✓ All necessary imports are included in fixedCode
        ✓ Severity levels are appropriate
        ✓ Focus on real issues, not nitpicks
        """);

    /**
     * Analyze code with enhanced prompting for better results
     */
    public String analyzeCode(String code, String filename, String language) {
        List<Message> messages = new ArrayList<>();
        messages.add(ENHANCED_SYSTEM_MESSAGE);

        // Add line numbers to help AI provide exact line references
        String numberedCode = addLineNumbers(code);

        String userPrompt = String.format("""
            Analyze the following %s code from file '%s'.
            
            CODE WITH LINE NUMBERS:
            ```%s
            %s
            ```
            
            Provide a comprehensive code review with:
            1. Exact line numbers for each issue
            2. Complete, working code fixes
            3. Clear explanations
            
            Focus on issues that truly matter: security, performance, bugs, and major code quality problems.
            For each issue, ensure "fixedCode" includes enough context (3-5 lines) and is ready to copy-paste.
            """, language, filename, language, numberedCode);

        messages.add(new UserMessage(userPrompt));

        Prompt prompt = new Prompt(messages);

        try {
            String response = chatClient.prompt(prompt).call().content();
            log.debug("AI Response for {}: {}", filename, response);
            return response;
        } catch (Exception e) {
            log.error("Error analyzing code with AI: ", e);
            throw new RuntimeException("AI analysis failed", e);
        }
    }

    /**
     * Analyze multiple files with cross-file context
     */
    public String analyzeMultipleFiles(Map<String, String> files) {
        List<Message> messages = new ArrayList<>();
        messages.add(ENHANCED_SYSTEM_MESSAGE);

        StringBuilder codebase = new StringBuilder();
        codebase.append("# CODEBASE ANALYSIS\n\n");
        codebase.append(String.format("Analyzing %d files for code quality, security, and best practices.\n\n", files.size()));

        files.forEach((filename, code) -> {
            String numberedCode = addLineNumbers(code);
            codebase.append(String.format("## File: %s\n\n", filename));
            codebase.append("```\n").append(numberedCode).append("\n```\n\n");
        });

        codebase.append("""
            
            ANALYSIS REQUIREMENTS:
            1. Review each file individually for issues
            2. Identify cross-file problems (duplicated logic, inconsistent patterns)
            3. For EACH issue, provide exact file path and line number
            4. Ensure "fixedCode" is complete and includes necessary context
            5. Focus on: security, performance, bugs, and significant quality issues
            
            IMPORTANT: When providing "fixedCode", include 3-5 lines before and after the fix so developers can locate and apply it easily.
            """);

        messages.add(new UserMessage(codebase.toString()));

        Prompt prompt = new Prompt(messages);

        try {
            String response = chatClient.prompt(prompt).call().content();
            log.debug("AI Response for multiple files: {}", response);
            return response;
        } catch (Exception e) {
            log.error("Error analyzing codebase with AI: ", e);
            throw new RuntimeException("AI analysis failed", e);
        }
    }

    /**
     * Suggest refactoring improvements
     */
    public String suggestRefactoring(String code, String context) {
        String userPrompt = String.format("""
            Context: %s
            
            Code to refactor:
            ```
            %s
            ```
            
            Provide specific, actionable refactoring suggestions with:
            1. Clear before/after examples
            2. Explanation of benefits
            3. Step-by-step implementation guide
            """, context, addLineNumbers(code));

        Prompt prompt = new Prompt(new UserMessage(userPrompt));

        try {
            return chatClient.prompt(prompt).call().content();
        } catch (Exception e) {
            log.error("Error generating refactoring suggestions: ", e);
            throw new RuntimeException("Refactoring suggestion failed", e);
        }
    }

    /**
     * Helper: Add line numbers to code for better AI reference
     */
    private String addLineNumbers(String code) {
        String[] lines = code.split("\n");
        StringBuilder numbered = new StringBuilder();

        for (int i = 0; i < lines.length; i++) {
            numbered.append(String.format("%4d | %s\n", i + 1, lines[i]));
        }

        return numbered.toString();
    }
}
