package com.habitloop.integration.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.habitloop.common.exception.InvalidRequestException;
import com.habitloop.common.exception.UnauthorizedException;
import com.habitloop.integration.config.GoogleHealthProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.UUID;

@Service
public class GoogleHealthWebhookService {

    private static final Logger log = LoggerFactory.getLogger(GoogleHealthWebhookService.class);
    private static final int MAX_PAYLOAD_BYTES = 512 * 1024;

    public enum Result { VERIFICATION, ACCEPTED }

    private final GoogleHealthProperties props;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public GoogleHealthWebhookService(GoogleHealthProperties props, JdbcTemplate jdbc, ObjectMapper mapper) {
        this.props = props;
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional
    public Result ingest(String authHeader, String signature, String rawBody) {
        authenticate(authHeader);
        if (!StringUtils.hasText(rawBody) || rawBody.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
            throw new InvalidRequestException("Webhook payload is required and must not exceed 512 KB");
        }

        JsonNode root;
        try {
            root = mapper.readTree(rawBody);
        } catch (Exception e) {
            throw new InvalidRequestException("Malformed webhook JSON");
        }

        if (root.isObject() && "verification".equals(root.path("type").asText(null))) {
            return Result.VERIFICATION;
        }
        if (!root.isArray()) {
            throw new InvalidRequestException("Expected a JSON array of notifications");
        }

        int stored = 0;
        for (JsonNode element : root) {
            JsonNode data = element.path("data");
            String healthUserId = data.path("healthUserId").asText(null);
            String dataType = data.path("dataType").asText(null);
            String operation = data.path("operation").asText("UPSERT");
            if (!StringUtils.hasText(healthUserId) || !StringUtils.hasText(dataType)) {
                log.warn("Google Health notification missing healthUserId/dataType — skipped");
                continue;
            }
            LocalDate civilDate = parseCivilDate(data.path("intervals"));
            jdbc.update("""
                    INSERT INTO google_health_webhook_inbox (id, health_user_id, data_type, operation, civil_date, raw)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID(), truncate(healthUserId, 80), truncate(dataType, 40),
                    truncate(operation, 12), civilDate, element.toString());
            stored++;
        }
        log.info("Google Health webhook: stored {} notification(s)", stored);
        return Result.ACCEPTED;
    }

    private void authenticate(String authHeader) {
        String expected = props.getWebhookSecret();
        if (!StringUtils.hasText(expected) || !StringUtils.hasText(authHeader) || !constantTimeEquals(authHeader, expected)) {
            throw new UnauthorizedException("Invalid webhook authorization");
        }
    }

    private LocalDate parseCivilDate(JsonNode intervals) {
        if (!intervals.isArray()) {
            return null;
        }
        for (JsonNode interval : intervals) {
            String iso = interval.path("civilIso8601TimeInterval").asText(null);
            if (StringUtils.hasText(iso)) {
                String start = iso.split("/")[0];
                if (start.length() >= 10) {
                    try {
                        return LocalDate.parse(start.substring(0, 10));
                    } catch (RuntimeException ignored) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
