package com.habitloop.integration.service;

import com.habitloop.common.exception.BusinessException;
import com.habitloop.integration.config.GoogleHealthProperties;
import com.habitloop.integration.entity.ConnectionStatus;
import com.habitloop.integration.entity.GoogleHealthAccount;
import com.habitloop.integration.event.GoogleHealthActivityPublisher;
import com.habitloop.integration.repository.GoogleHealthAccountRepository;
import com.habitloop.integration.service.GoogleHealthClient.DailyValue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GoogleHealthSyncServiceTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Mock private GoogleHealthAccountRepository accounts;
    @Mock private GoogleHealthService googleHealthService;
    @Mock private GoogleHealthClient client;
    @Mock private GoogleHealthActivityPublisher publisher;
    @Mock private TransactionTemplate transactions;

    private final GoogleHealthProperties props = new GoogleHealthProperties();
    private GoogleHealthSyncService service;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private GoogleHealthAccount account;

    @BeforeEach
    void setUp() {
        props.setEnabled(true);
        props.setSyncEnabled(true);
        props.setSyncLookbackDays(7);
        props.setSyncMaxWindowDays(30);
        service = new GoogleHealthSyncService(props, accounts, googleHealthService, client, publisher,
                transactions, "kafka");

        // Run the transaction callback inline.
        doAnswer(inv -> {
            inv.<Consumer<TransactionStatus>>getArgument(0).accept(mock(TransactionStatus.class));
            return null;
        }).when(transactions).executeWithoutResult(any());

        account = new GoogleHealthAccount();
        account.setId(UUID.randomUUID());
        account.setTenantId(tenantId);
        account.setUserId(userId);
        account.setHealthUserId("gh1");
        account.setStatus(ConnectionStatus.CONNECTED);
    }

    @Test
    void emitsNormalizedActivityPerDataTypeForCompletedDays() {
        LocalDate yesterday = LocalDate.now(IST).minusDays(1);
        when(accounts.findByStatus(ConnectionStatus.CONNECTED)).thenReturn(List.of(account));
        when(googleHealthService.validAccessToken(account)).thenReturn("tok");
        when(client.fetchDailyRollup(eq("tok"), eq("steps"), any(), eq(yesterday)))
                .thenReturn(List.of(new DailyValue(yesterday, new BigDecimal("8000"))));
        when(client.fetchSleepDaily(eq("tok"), any(), eq(yesterday)))
                .thenReturn(List.of(new DailyValue(yesterday, new BigDecimal("420"))));
        when(client.fetchDailyRollup(eq("tok"), eq("heart-rate"), any(), eq(yesterday)))
                .thenReturn(List.of(new DailyValue(yesterday, new BigDecimal("60"))));

        service.syncAll();

        verify(publisher).publish(eq(tenantId.toString()), eq(userId.toString()), eq("ACTIVITY"),
                eq(new BigDecimal("8000")), eq("steps"), any(), eq("gh1:steps:" + yesterday));
        verify(publisher).publish(eq(tenantId.toString()), eq(userId.toString()), eq("SLEEP"),
                eq(new BigDecimal("420")), eq("minutes"), any(), eq("gh1:sleep:" + yesterday));
        verify(publisher).publish(eq(tenantId.toString()), eq(userId.toString()), eq("HEART_RATE"),
                eq(new BigDecimal("60")), eq("bpm"), any(), eq("gh1:heart-rate:" + yesterday));
        assertThat(account.getLastSyncedDate()).isEqualTo(yesterday);
        assertThat(account.getLastSyncAt()).isNotNull();
        verify(accounts).save(account);
    }

    @Test
    void skipsAccountAlreadySyncedThroughYesterday() {
        account.setLastSyncedDate(LocalDate.now(IST).minusDays(1));
        when(accounts.findByStatus(ConnectionStatus.CONNECTED)).thenReturn(List.of(account));

        service.syncAll();

        verify(googleHealthService, never()).validAccessToken(any());
        verify(publisher, never()).publish(any(), any(), any(), any(), any(), any(), any());
        verify(accounts, never()).save(any());
    }

    @Test
    void marksAccountErrorWhenNoLongerLinked() {
        when(accounts.findByStatus(ConnectionStatus.CONNECTED)).thenReturn(List.of(account));
        when(googleHealthService.validAccessToken(account)).thenReturn("tok");
        when(client.fetchDailyRollup(eq("tok"), eq("steps"), any(), any()))
                .thenThrow(new BusinessException("GOOGLE_HEALTH_NOT_LINKED", "unlinked"));
        when(accounts.findById(account.getId())).thenReturn(Optional.of(account));

        service.syncAll();

        assertThat(account.getStatus()).isEqualTo(ConnectionStatus.ERROR);
        verify(publisher, never()).publish(any(), any(), any(), any(), any(), any(), any());
        verify(accounts).save(account);
    }

    @Test
    void doesNothingWhenSyncDisabled() {
        props.setSyncEnabled(false);

        service.syncAll();

        verify(accounts, never()).findByStatus(any());
    }
}
