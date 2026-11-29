package com.habitloop.integration.controller;

import com.habitloop.integration.dto.GoogleHealthAuthorizeResponse;
import com.habitloop.integration.dto.GoogleHealthCallbackRequest;
import com.habitloop.integration.dto.GoogleHealthStatusResponse;
import com.habitloop.integration.service.GoogleHealthService;
import com.habitloop.integration.service.GoogleHealthSyncService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/integrations/google-health")
@Tag(name = "Google Health")
public class GoogleHealthController {

    private final GoogleHealthService service;
    private final GoogleHealthSyncService syncService;

    public GoogleHealthController(GoogleHealthService service, GoogleHealthSyncService syncService) {
        this.service = service;
        this.syncService = syncService;
    }

    @GetMapping("/authorize-url")
    @Operation(summary = "Build the Google OAuth authorize URL to redirect the user to")
    public GoogleHealthAuthorizeResponse authorizeUrl(@RequestParam(required = false) String state) {
        return service.authorizeUrl(state);
    }

    @PostMapping("/callback")
    @Operation(summary = "Exchange the OAuth code for tokens and connect the account")
    public GoogleHealthStatusResponse callback(@Valid @RequestBody GoogleHealthCallbackRequest request) {
        return service.connect(request.code());
    }

    @GetMapping("/status")
    @Operation(summary = "Current Google Health connection status for the signed-in user")
    public GoogleHealthStatusResponse status() {
        return service.status();
    }

    @PostMapping("/sync")
    @Operation(summary = "Pull the latest Google Health data now (on-demand sync for the signed-in user)")
    public GoogleHealthStatusResponse sync() {
        return syncService.syncNow();
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Disconnect Google Health (revoke tokens and remove the connection)")
    public void disconnect() {
        service.disconnect();
    }
}
