package com.habitloop.integration.event;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.habitloop.common.event.EventEnvelope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@Component
public class GoogleHealthActivityPublisher {

    public static final String TOPIC = "partner.event.received";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public GoogleHealthActivityPublisher(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void publish(String tenantId, String userId, String activityType, BigDecimal value, String unit,
                        OffsetDateTime occurredAt, String externalEventId) {
        RawActivity raw = new RawActivity(activityType, value, unit, occurredAt);
        PartnerEventPayload payload = new PartnerEventPayload(tenantId, userId, externalEventId, raw);
        String idempotencyKey = tenantId + ":" + userId + ":" + externalEventId;
        EventEnvelope<PartnerEventPayload> envelope = EventEnvelope.create(
                TOPIC, tenantId, null, idempotencyKey, payload);
        try {
            jdbc.update("INSERT INTO partner_event_outbox (id, partition_key, envelope) VALUES (?, ?, ?)",
                    UUID.fromString(envelope.eventId()), tenantId + ":" + userId,
                    objectMapper.writeValueAsString(envelope));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize Google Health partner event", e);
        }
    }

    private record PartnerEventPayload(String tenantId, String userId, String externalEventId, RawActivity rawPayload) {
    }

    private record RawActivity(String type, BigDecimal value, String unit, OffsetDateTime occurredAt) {
    }
}
