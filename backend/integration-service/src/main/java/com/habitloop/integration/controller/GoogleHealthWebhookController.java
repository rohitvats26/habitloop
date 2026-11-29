package com.habitloop.integration.controller;

import com.habitloop.integration.service.GoogleHealthWebhookService;
import com.habitloop.integration.service.GoogleHealthWebhookService.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/webhooks/google-health")
@Tag(name = "Webhooks")
public class GoogleHealthWebhookController {

    private final GoogleHealthWebhookService service;

    public GoogleHealthWebhookController(GoogleHealthWebhookService service) {
        this.service = service;
    }

    @PostMapping
    @Operation(summary = "Receive a Google Health notification (shared-secret authenticated)")
    public ResponseEntity<Void> receive(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "GOOGLE-HEALTH-API-SIGNATURE", required = false) String signature,
            @RequestBody(required = false) String rawBody) {
        Result result = service.ingest(authorization, signature, rawBody);
        return ResponseEntity.status(result == Result.VERIFICATION ? HttpStatus.OK : HttpStatus.NO_CONTENT).build();
    }
}
