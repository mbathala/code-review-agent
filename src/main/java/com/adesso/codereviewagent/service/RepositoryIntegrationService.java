package com.adesso.codereviewagent.service;

import com.adesso.codereviewagent.dto.RepositoryConfig;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.gitlab4j.api.GitLabApi;
import org.gitlab4j.api.models.Project;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GitHub;
import org.kohsuke.github.GitHubBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Stream;

@Slf4j
@Service
public class RepositoryIntegrationService {

    //private static final String TEMP_DIR = System.getProperty("java.io.tmpdir") + "/code-review";
    @Value("${code-review.temp-directory:/tmp/code-review}") // Use a safe default for Unix/Mac
    private String TEMP_DIR;

    public Map<String, String> cloneAndAnalyzeRepository(RepositoryConfig config) {
        String repoType = config.getType().toLowerCase();

        return switch (repoType) {
            case "github" -> cloneGitHubRepo(config);
            case "gitlab" -> cloneGitLabRepo(config);
            default -> cloneGenericGitRepo(config);
        };
    }

    private Map<String, String> cloneGitHubRepo(RepositoryConfig config) {
        try {
            GitHub github = new GitHubBuilder()
                    .withOAuthToken(config.getToken())
                    .build();

            String[] parts = extractRepoPath(config.getUrl());
            GHRepository repository = github.getRepository(parts[0] + "/" + parts[1]);

            log.info("Cloning GitHub repository: {}", repository.getFullName());

            return cloneAndReadFiles(config.getUrl(), config.getBranch(), config.getToken());

        } catch (IOException e) {
            log.error("Error accessing GitHub repository", e);
            throw new RuntimeException("Failed to clone GitHub repository", e);
        }
    }

    private Map<String, String> cloneGitLabRepo(RepositoryConfig config) {
        try {
            GitLabApi gitLabApi = new GitLabApi(getGitLabHost(config.getUrl()), config.getToken());

            String projectPath = extractGitLabProjectPath(config.getUrl());
            Project project = gitLabApi.getProjectApi().getProject(projectPath);

            log.info("Cloning GitLab repository: {}", project.getPathWithNamespace());

            return cloneAndReadFiles(config.getUrl(), config.getBranch(), config.getToken());

        } catch (Exception e) {
            log.error("Error accessing GitLab repository", e);
            throw new RuntimeException("Failed to clone GitLab repository", e);
        }
    }

    private Map<String, String> cloneGenericGitRepo(RepositoryConfig config) {
        return cloneAndReadFiles(config.getUrl(), config.getBranch(), config.getToken());
    }

    private Map<String, String> cloneAndReadFiles(String repoUrl, String branch, String token) {
        Path tempRepoPath = null;

        try {
            //tempRepoPath = Files.createTempDirectory(Paths.get(TEMP_DIR), "repo-");
            Path baseTempPath = Paths.get(TEMP_DIR); // Use the injected 'tempDir'

            // FIX: Ensure the base directory and any necessary parents exist
            Files.createDirectories(baseTempPath);

            tempRepoPath = Files.createTempDirectory(baseTempPath, "repo-");

            Git git = Git.cloneRepository()
                    .setURI(repoUrl)
                    .setDirectory(tempRepoPath.toFile())
                    .setBranch(branch)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider(token, ""))
                    .call();

            log.info("Repository cloned successfully to: {}", tempRepoPath);

            Map<String, String> files = readSourceFiles(tempRepoPath);

            git.close();

            return files;

        } catch (GitAPIException | IOException e) {
            log.error("Error cloning repository", e);
            throw new RuntimeException("Failed to clone repository", e);
        } finally {
            if (tempRepoPath != null) {
                try {
                    deleteDirectory(tempRepoPath.toFile());
                } catch (IOException e) {
                    log.warn("Failed to cleanup temporary directory", e);
                }
            }
        }
    }

    private Map<String, String> readSourceFiles(Path repoPath) throws IOException {
        Map<String, String> files = new HashMap<>();

        Set<String> supportedExtensions = Set.of(".java", ".js", ".ts", ".py", ".go", ".rb", ".php", ".cs");
        Set<String> ignoredDirs = Set.of(".git", "node_modules", "target", "build", "dist", ".gradle");

        try (Stream<Path> paths = Files.walk(repoPath)) {
            paths
                    .filter(Files::isRegularFile)
                    .filter(path -> supportedExtensions.stream().anyMatch(ext ->
                            path.toString().toLowerCase().endsWith(ext)))
                    .filter(path -> ignoredDirs.stream().noneMatch(dir ->
                            path.toString().contains(File.separator + dir + File.separator)))
                    .forEach(path -> {
                        try {
                            String relativePath = repoPath.relativize(path).toString();
                            String content = Files.readString(path);
                            files.put(relativePath, content);
                        } catch (IOException e) {
                            log.warn("Failed to read file: {}", path, e);
                        }
                    });
        }

        log.info("Read {} source files from repository", files.size());
        return files;
    }

    private String[] extractRepoPath(String url) {
        // Extract owner/repo from GitHub URL
        String path = url.replace("https://github.com/", "")
                .replace(".git", "");
        return path.split("/");
    }

    private String getGitLabHost(String url) {
        if (url.contains("gitlab.com")) {
            return "https://gitlab.com";
        }
        // Extract custom GitLab host
        return url.substring(0, url.indexOf("/", 8));
    }

    private String extractGitLabProjectPath(String url) {
        return url.substring(url.indexOf("/", 8) + 1)
                .replace(".git", "");
    }

    private void deleteDirectory(File directory) throws IOException {
        if (directory.exists()) {
            File[] files = directory.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.isDirectory()) {
                        deleteDirectory(file);
                    } else {
                        file.delete();
                    }
                }
            }
            directory.delete();
        }
    }
}
