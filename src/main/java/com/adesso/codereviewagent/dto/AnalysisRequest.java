package com.adesso.codereviewagent.dto;

import lombok.Data;
import java.util.List;
import java.util.Map;

@Data
public class AnalysisRequest {
    private String code;
    private String filename;
    private String language;
}
