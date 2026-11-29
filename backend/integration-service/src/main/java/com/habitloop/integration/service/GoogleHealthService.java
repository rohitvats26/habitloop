package com.habitloop.integration.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.habitloop.common.exception.BusinessException;
import com.habitloop.common.exception.ResourceNotFoundException;
import com.habitloop.common.security.SecurityUtils;
import com.habitloop.integration.config.GoogleHealthProperties;
import com.habitloop.integration.dto.GoogleHealthAuthorizeResponse;
import com.habitloop.integration.event.GoogleHealthConnectedEvent;
import com.habitloop.integration.dto.GoogleHealthStatusResponse;
import com.habitloop.integration.entity.ConnectionStatus;
import com.habitloop.integration.entity.GoogleHealthAccount;
import com.habitloop.integration.repository.GoogleHealthAccountRepository;
import com.habitloop.integration.security.SecretStore;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.OffsetDateTime;
import java.util.UUID;

@Service
public class GoogleHealthService {

    private static final long REFRESH_SKEW_SECONDS = 60;

    private final GoogleHealthProperties props;
    private final GoogleHealthClient client;
    private final GoogleHealthAccountRepository accounts;
    private final SecretStore secretStore;
    private final ObjectMapper mapper;
    private final ApplicationEventPublisher events;

    public GoogleHealthService(GoogleHealthProperties props, GoogleHealthClient client,
                              GoogleHealthAccountRepository accounts, SecretStore secretStore, ObjectMapper mapper,
                              ApplicationEventPublisher events) {
        this.props = props;
        this.client = client;
        this.accounts = accounts;
        this.secretStore = secretStore;
        this.mapper = mapper;
        this.events = events;
    }

    public GoogleHealthAuthorizeResponse authorizeUrl(String state) {
        requireEnabled();
        String url = UriComponentsBuilder.fromUriString(props.getAuthorizeUri())
                .queryParam("response_type", "code")
                .queryParam("client_id", props.getClientId())
                .queryParam("redirect_uri", props.getRedirectUri())
                .queryParam("scope", props.getScopes())
                .queryParam("access_type", "offline")
                .queryParam("prompt", "consent")
                // no include_granted_scopes — it trips 403 DISALLOWED_OAUTH_SCOPES on restricted Health scopes
                .queryParam("state", state == null ? "" : state)
                .encode()
                .toUriString();
        return new GoogleHealthAuthorizeResponse(url);
    }

    @Transactional
    public GoogleHealthStatusResponse connect(String code) {
        requireEnabled();
        UUID tenantId = tenantId();
        UUID userId = userId();

        GoogleHealthClient.GoogleHealthTokens tokens = client.exchangeCode(code);
        if (tokens.refreshToken() == null || tokens.refreshToken().isBlank()) {
            throw new BusinessException("GOOGLE_NO_REFRESH_TOKEN",
                    "Google did not return a refresh token; reconnect and grant offline access");
        }
        String healthUserId = client.fetchHealthUserId(tokens.accessToken());

        GoogleHealthAccount account = accounts.findByUserIdAndTenantId(userId, tenantId)
                .orElseGet(GoogleHealthAccount::new);
        String ref = account.getTokenSecretRef() != null
                ? account.getTokenSecretRef()
                : props.getTokenRefPrefix() + "/" + UUID.randomUUID();

        storeTokens(ref, tokens.accessToken(), tokens.refreshToken(), tokens.scope(), tokens.expiresInSeconds());

        account.setTenantId(tenantId);
        account.setUserId(userId);
        account.setHealthUserId(healthUserId);
        account.setTokenSecretRef(ref);
        account.setScopes(tokens.scope() != null ? tokens.scope() : props.getScopes());
        account.setAccessExpiresAt(OffsetDateTime.now().plusSeconds(tokens.expiresInSeconds()));
        account.setStatus(ConnectionStatus.CONNECTED);
        accounts.save(account);

        events.publishEvent(new GoogleHealthConnectedEvent(account.getId()));
        return toStatus(account);
    }

    @Transactional(readOnly = true)
    public GoogleHealthStatusResponse status() {
        return accounts.findByUserIdAndTenantId(userId(), tenantId())
                .filter(a -> a.getStatus() == ConnectionStatus.CONNECTED)
                .map(this::toStatus)
                .orElseGet(GoogleHealthStatusResponse::notConnected);
    }

    @Transactional
    public void disconnect() {
        GoogleHealthAccount account = accounts.findByUserIdAndTenantId(userId(), tenantId())
                .orElseThrow(() -> new ResourceNotFoundException("GoogleHealthAccount", userId()));
        try {
            StoredTokens stored = readTokens(account.getTokenSecretRef());
            if (stored != null && stored.refreshToken() != null) {
                client.revoke(stored.refreshToken());
            }
        } catch (RuntimeException ignored) {
            // best-effort revoke
        }
        accounts.delete(account);
    }

    @Transactional
    public String validAccessToken(GoogleHealthAccount account) {
        StoredTokens stored = readTokens(account.getTokenSecretRef());
        if (stored == null) {
            throw new BusinessException("GOOGLE_HEALTH_RECONNECT_REQUIRED",
                    "Your Google Health session was lost (service restart). Please disconnect and connect again.");
        }
        boolean expired = account.getAccessExpiresAt() == null
                || account.getAccessExpiresAt().minusSeconds(REFRESH_SKEW_SECONDS).isBefore(OffsetDateTime.now());
        if (!expired) {
            return stored.accessToken();
        }
        GoogleHealthClient.GoogleHealthTokens refreshed = client.refresh(stored.refreshToken());
        String refreshToken = refreshed.refreshToken() != null ? refreshed.refreshToken() : stored.refreshToken();
        String scope = refreshed.scope() != null ? refreshed.scope() : stored.scope();
        storeTokens(account.getTokenSecretRef(), refreshed.accessToken(), refreshToken, scope,
                refreshed.expiresInSeconds());
        account.setAccessExpiresAt(OffsetDateTime.now().plusSeconds(refreshed.expiresInSeconds()));
        account.setScopes(scope);
        accounts.save(account);
        return refreshed.accessToken();
    }

    private void storeTokens(String ref, String accessToken, String refreshToken, String scope, long expiresIn) {
        StoredTokens blob = new StoredTokens(accessToken, refreshToken,
                OffsetDateTime.now().plusSeconds(expiresIn).toString(), scope);
        try {
            secretStore.store(ref, mapper.writeValueAsString(blob));
        } catch (JsonProcessingException e) {
            throw new BusinessException("GOOGLE_TOKEN_STORE", "Could not serialize Google Health tokens");
        }
    }

    private StoredTokens readTokens(String ref) {
        String json = secretStore.resolve(ref);
        if (json == null) {
            return null;
        }
        try {
            return mapper.readValue(json, StoredTokens.class);
        } catch (JsonProcessingException e) {
            throw new BusinessException("GOOGLE_TOKEN_READ", "Could not read stored Google Health tokens");
        }
    }

    private GoogleHealthStatusResponse toStatus(GoogleHealthAccount a) {
        return new GoogleHealthStatusResponse(a.getStatus() == ConnectionStatus.CONNECTED,
                a.getHealthUserId(), a.getScopes(), a.getConnectedAt(), a.getLastSyncAt());
    }

    private void requireEnabled() {
        if (!props.isEnabled() || props.getClientId().isBlank()) {
            throw new BusinessException("GOOGLE_HEALTH_NOT_CONFIGURED", "Google Health integration is not configured");
        }
    }

    private UUID tenantId() {
        return UUID.fromString(SecurityUtils.currentTenantId());
    }

    private UUID userId() {
        return UUID.fromString(SecurityUtils.currentUserId());
    }

    private record StoredTokens(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("refresh_token") String refreshToken,
            @JsonProperty("expires_at") String expiresAt,
            @JsonProperty("scope") String scope) {
    }
}
