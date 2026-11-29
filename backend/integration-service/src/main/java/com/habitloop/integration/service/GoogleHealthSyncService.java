package com.habitloop.integration.service;

import com.habitloop.common.exception.BusinessException;
import com.habitloop.common.security.SecurityUtils;
import com.habitloop.common.tenant.TenantContext;
import com.habitloop.integration.config.GoogleHealthProperties;
import com.habitloop.integration.dto.GoogleHealthStatusResponse;
import com.habitloop.integration.entity.ConnectionStatus;
import com.habitloop.integration.entity.GoogleHealthAccount;
import com.habitloop.integration.event.GoogleHealthActivityPublisher;
import com.habitloop.integration.event.GoogleHealthConnectedEvent;
import com.habitloop.integration.repository.GoogleHealthAccountRepository;
import com.habitloop.integration.service.GoogleHealthClient.DailyValue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

@Service
public class GoogleHealthSyncService {

    private static final Logger log = LoggerFactory.getLogger(GoogleHealthSyncService.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final GoogleHealthProperties props;
    private final GoogleHealthAccountRepository accounts;
    private final GoogleHealthService googleHealthService;
    private final GoogleHealthClient client;
    private final GoogleHealthActivityPublisher publisher;
    private final TransactionTemplate transactions;
    private final String transport;

    public GoogleHealthSyncService(GoogleHealthProperties props, GoogleHealthAccountRepository accounts,
                                   GoogleHealthService googleHealthService, GoogleHealthClient client,
                                   GoogleHealthActivityPublisher publisher, TransactionTemplate transactions,
                                   @Value("${habitloop.events.transport:none}") String transport) {
        this.props = props;
        this.accounts = accounts;
        this.googleHealthService = googleHealthService;
        this.client = client;
        this.publisher = publisher;
        this.transactions = transactions;
        this.transport = transport;
    }

    @Scheduled(fixedDelayString = "${habitloop.google-health.sync-interval-ms:3600000}",
            initialDelayString = "${habitloop.google-health.sync-initial-delay-ms:60000}")
    public void syncAll() {
        if (!syncable()) {
            return;
        }
        List<GoogleHealthAccount> connected = accounts.findByStatus(ConnectionStatus.CONNECTED);
        log.info("Google Health sync: {} connected account(s)", connected.size());
        for (GoogleHealthAccount account : connected) {
            processAccount(account);
        }
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onConnected(GoogleHealthConnectedEvent event) {
        if (!syncable()) {
            return;
        }
        accounts.findById(event.accountId())
                .filter(a -> a.getStatus() == ConnectionStatus.CONNECTED)
                .ifPresent(account -> {
                    log.info("Google Health: initial sync for just-connected account {}", account.getId());
                    processAccount(account);
                });
    }

    public GoogleHealthStatusResponse syncNow() {
        if (!props.isEnabled() || "none".equals(transport)) {
            throw new BusinessException("GOOGLE_HEALTH_SYNC_UNAVAILABLE",
                    "Google Health sync is not available (integration or events transport not configured)");
        }
        java.util.UUID tenantId = java.util.UUID.fromString(SecurityUtils.currentTenantId());
        java.util.UUID userId = java.util.UUID.fromString(SecurityUtils.currentUserId());
        GoogleHealthAccount account = accounts.findByUserIdAndTenantId(userId, tenantId)
                .filter(a -> a.getStatus() == ConnectionStatus.CONNECTED)
                .orElseThrow(() -> new BusinessException("GOOGLE_HEALTH_NOT_CONNECTED",
                        "Google Health is not connected"));
        transactions.executeWithoutResult(status -> syncAccount(account));
        return googleHealthService.status();
    }

    private boolean syncable() {
        if (!props.isEnabled() || !props.isSyncEnabled()) {
            return false;
        }
        if ("none".equals(transport)) {
            log.warn("Google Health sync is enabled but events transport is 'none'; skipping (emitted events "
                    + "would never be relayed)");
            return false;
        }
        return true;
    }

    private void processAccount(GoogleHealthAccount account) {
        try {
            TenantContext.setTenantId(account.getTenantId().toString());
            transactions.executeWithoutResult(status -> syncAccount(account));
        } catch (BusinessException e) {
            if ("GOOGLE_HEALTH_NOT_LINKED".equals(e.getCode())) {
                markError(account);
                log.warn("Google Health account {} no longer linked; marked ERROR", account.getId());
            } else {
                log.warn("Google Health sync failed for account {} ({}); will retry next run",
                        account.getId(), e.getCode());
            }
        } catch (RuntimeException e) {
            log.error("Unexpected Google Health sync error for account {}; will retry next run",
                    account.getId(), e);
        } finally {
            TenantContext.clear();
        }
    }

    private void syncAccount(GoogleHealthAccount account) {
        LocalDate today = LocalDate.now(IST);
        LocalDate yesterday = today.minusDays(1);
        LocalDate from = account.getLastSyncedDate() != null
                ? account.getLastSyncedDate().plusDays(1)
                : today.minusDays(props.getSyncLookbackDays());
        LocalDate earliest = yesterday.minusDays(Math.max(props.getSyncMaxWindowDays() - 1, 0));
        if (from.isBefore(earliest)) {
            from = earliest;
        }
        if (from.isAfter(yesterday)) {
            return;
        }

        String accessToken = googleHealthService.validAccessToken(account);
        String tenantId = account.getTenantId().toString();
        String userId = account.getUserId().toString();
        int emitted = 0;

        for (GoogleHealthDataType type : GoogleHealthDataType.values()) {
            // sleep comes from reconcile; steps/heart-rate from dailyRollUp
            List<DailyValue> values = type == GoogleHealthDataType.SLEEP
                    ? client.fetchSleepDaily(accessToken, from, yesterday)
                    : client.fetchDailyRollup(accessToken, type.googleType, from, yesterday);
            for (DailyValue v : values) {
                if (v.date() == null || v.value() == null
                        || v.date().isBefore(from) || v.date().isAfter(yesterday) || v.value().signum() < 0) {
                    continue;
                }
                BigDecimal value = v.value().scale() > 2 ? v.value().setScale(2, RoundingMode.HALF_UP) : v.value();
                OffsetDateTime occurredAt = v.date().atTime(12, 0).atZone(IST).toOffsetDateTime();
                String externalEventId = account.getHealthUserId() + ":" + type.googleType + ":" + v.date();
                publisher.publish(tenantId, userId, type.activityType, value, type.unit, occurredAt, externalEventId);
                emitted++;
            }
        }

        account.setLastSyncedDate(yesterday);
        account.setLastSyncAt(OffsetDateTime.now());
        accounts.save(account);
        log.info("Google Health sync: account {} emitted {} activity event(s) for {}..{}",
                account.getId(), emitted, from, yesterday);
    }

    private void markError(GoogleHealthAccount account) {
        try {
            transactions.executeWithoutResult(status -> {
                GoogleHealthAccount fresh = accounts.findById(account.getId()).orElse(null);
                if (fresh != null) {
                    fresh.setStatus(ConnectionStatus.ERROR);
                    accounts.save(fresh);
                }
            });
        } catch (RuntimeException e) {
            log.warn("Could not mark Google Health account {} as ERROR", account.getId(), e);
        }
    }
}
