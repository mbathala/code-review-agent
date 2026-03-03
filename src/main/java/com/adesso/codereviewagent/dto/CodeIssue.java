package com.adesso.codereviewagent.dto;

import lombok.Data;
import java.util.List;
import java.util.Map;

@Data
public class CodeIssue {
    private String id;
    private String severity;
    private String title;
    private String description;
    private String file;
    private int line;
    private String code;
    private String fixedCode;
    private String suggestion;
    private String category;
}
