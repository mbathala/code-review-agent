package com.adesso.codereviewagent.dto;

import lombok.Data;
import java.util.List;
import java.util.Map;

@Data
public class RepositoryConfig {
    private String type;      // github, gitlab, bitbucket
    private String url;
    private String branch;
    private String token;
}
