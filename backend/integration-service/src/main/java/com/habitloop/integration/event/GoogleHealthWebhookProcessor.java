package com.habitloop.integration.event;

import com.habitloop.common.tenant.TenantContext;
import com.habitloop.integration.config.GoogleHealthProperties;
import com.habitloop.integration.entity.ConnectionStatus;
import com.habitloop.integration.entity.GoogleHealthAccount;
import com.habitloop.integration.repository.GoogleHealthAccountRepository;
import com.habitloop.integration.service.GoogleHealthClient;
import com.habitloop.integration.service.GoogleHealthClient.DailyValue;
import com.habitloop.integration.service.GoogleHealthDataType;
import com.habitloop.integration.service.GoogleHealthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
@ConditionalOnExpression("'${habitloop.events.transport:none}' == 'kafka' || '${habitloop.events.transport:none}' == 'eventbridge'")
public class GoogleHealthWebhookProcessor {

    private static final Logger log = LoggerFactory.getLogger(GoogleHealthWebhookProcessor.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int BATCH = 50;

    private final GoogleHealthProperties props;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final GoogleHealthAccountRepository accounts;
    private final GoogleHealthService googleHealthService;
    private final GoogleHealthClient client;
    private final GoogleHealthActivityPublisher publisher;

    public GoogleHealthWebhookProcessor(GoogleHealthProperties props, JdbcTemplate jdbc,
                                        TransactionTemplate transactions, GoogleHealthAccountRepository accounts,
                                        GoogleHealthService googleHealthService, GoogleHealthClient client,
                                        GoogleHealthActivityPublisher publisher) {
        this.props = props;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.accounts = accounts;
        this.googleHealthService = googleHealthService;
        this.client = client;
        this.publisher = publisher;
    }

    @Scheduled(fixedDelayString = "${habitloop.google-health.webhook-drain-ms:10000}",
            initialDelayString = "${habitloop.google-health.webhook-drain-ms:10000}")
    public void drain() {
        if (!props.isEnabled()) {
            return;
        }
        for (int i = 0; i < BATCH; i++) {
            InboxRow row = claim();
            if (row == null) {
                return;
            }
            try {
                List<Emit> emits = resolve(row);
                finalizeOk(row.id(), emits);
            } catch (RuntimeException e) {
                backoff(row.id(), e);
            }
        }
    }

    private InboxRow claim() {
        return transactions.execute(status -> {
            List<InboxRow> rows = jdbc.query("""
                    SELECT id, health_user_id, data_type, operation, civil_date
                    FROM google_health_webhook_inbox
                    WHERE processed_at IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP
                    ORDER BY received_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, ROW_MAPPER);
            if (rows.isEmpty()) {
                return null;
            }
            InboxRow row = rows.get(0);
            jdbc.update("UPDATE google_health_webhook_inbox SET next_attempt_at = CURRENT_TIMESTAMP "
                    + "+ INTERVAL '2 minutes' WHERE id = ?", row.id());
            return row;
        });
    }

    private List<Emit> resolve(InboxRow row) {
        if (!"UPSERT".equals(row.operation()) || row.civilDate() == null) {
            return List.of();
        }
        Optional<GoogleHealthDataType> type = GoogleHealthDataType.byGoogleType(row.dataType());
        if (type.isEmpty()) {
            return List.of();
        }
        List<GoogleHealthAccount> matches = accounts.findByHealthUserIdAndStatus(
                row.healthUserId(), ConnectionStatus.CONNECTED);
        List<Emit> emits = new ArrayList<>();
        for (GoogleHealthAccount account : matches) {
            try {
                TenantContext.setTenantId(account.getTenantId().toString());
                String token = googleHealthService.validAccessToken(account);
                List<DailyValue> values = client.fetchDailyRollup(token, row.dataType(), row.civilDate(), row.civilDate());
                for (DailyValue v : values) {
                    if (v.date() == null || !v.date().equals(row.civilDate()) || v.value() == null
                            || v.value().signum() < 0) {
                        continue;
                    }
                    BigDecimal value = v.value().scale() > 2 ? v.value().setScale(2, RoundingMode.HALF_UP) : v.value();
                    OffsetDateTime occurredAt = row.civilDate().atTime(12, 0).atZone(IST).toOffsetDateTime();
                    String externalEventId = account.getHealthUserId() + ":" + row.dataType() + ":" + row.civilDate();
                    emits.add(new Emit(account.getTenantId().toString(), account.getUserId().toString(),
                            type.get().activityType, value, type.get().unit, occurredAt, externalEventId));
                }
            } finally {
                TenantContext.clear();
            }
        }
        return emits;
    }

    private void finalizeOk(UUID id, List<Emit> emits) {
        transactions.executeWithoutResult(status -> {
            for (Emit e : emits) {
                publisher.publish(e.tenantId(), e.userId(), e.activityType(), e.value(), e.unit(),
                        e.occurredAt(), e.externalEventId());
            }
            jdbc.update("UPDATE google_health_webhook_inbox SET processed_at = CURRENT_TIMESTAMP WHERE id = ?", id);
        });
        if (!emits.isEmpty()) {
            log.info("Google Health webhook: processed notification {} -> {} activity event(s)", id, emits.size());
        }
    }

    private void backoff(UUID id, RuntimeException e) {
        log.warn("Google Health webhook processing failed for {}; will retry", id, e);
        String error = e.toString();
        transactions.executeWithoutResult(status -> jdbc.update("""
                UPDATE google_health_webhook_inbox SET attempts = attempts + 1,
                  next_attempt_at = CURRENT_TIMESTAMP + INTERVAL '2 minutes', last_error = ?
                WHERE id = ?
                """, error.substring(0, Math.min(error.length(), 500)), id));
    }

    private static final RowMapper<InboxRow> ROW_MAPPER = (rs, n) -> new InboxRow(
            rs.getObject("id", UUID.class),
            rs.getString("health_user_id"),
            rs.getString("data_type"),
            rs.getString("operation"),
            rs.getObject("civil_date", LocalDate.class));

    private record InboxRow(UUID id, String healthUserId, String dataType, String operation, LocalDate civilDate) {
    }

    private record Emit(String tenantId, String userId, String activityType, BigDecimal value, String unit,
                        OffsetDateTime occurredAt, String externalEventId) {
    }
}
