package com.adesso.codereviewagent.controller;

import com.adesso.codereviewagent.service.GitHubWebhookService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/webhook")
@RequiredArgsConstructor
public class WebhookController {

    private final GitHubWebhookService githubWebhookService;
    private final ObjectMapper objectMapper;

    @PostMapping("/github")
    public ResponseEntity<?> handleGitHubWebhook(
            @RequestHeader(value = "X-GitHub-Event", required = false) String event,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature,
            @RequestBody String payload) {

        log.info("Received GitHub webhook event: {}", event);

        // Verify signature for security
        if (!githubWebhookService.verifySignature(signature, payload)) {
            log.error("Invalid webhook signature");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid signature"));
        }

        try {
            Map<String, Object> payloadMap = objectMapper.readValue(payload, Map.class);

            switch (event) {
                case "pull_request":
                    githubWebhookService.handlePullRequestEvent(payloadMap);
                    break;

                case "push":
                    log.info("Push event received - implement if needed");
                    break;

                case "ping":
                    log.info("Ping event received - webhook configured successfully");
                    return ResponseEntity.ok(Map.of("message", "pong"));

                default:
                    log.info("Unhandled event type: {}", event);
            }

            return ResponseEntity.ok(Map.of("status", "processed"));

        } catch (Exception e) {
            log.error("Error processing webhook", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/github/test")
    public ResponseEntity<?> testWebhook() {
        return ResponseEntity.ok(Map.of(
                "status", "webhook endpoint is ready",
                "url", "/api/webhook/github"
        ));
    }
}
