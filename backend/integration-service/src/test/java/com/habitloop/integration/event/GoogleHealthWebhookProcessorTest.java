package com.habitloop.integration.event;

import com.habitloop.integration.config.GoogleHealthProperties;
import com.habitloop.integration.entity.ConnectionStatus;
import com.habitloop.integration.entity.GoogleHealthAccount;
import com.habitloop.integration.repository.GoogleHealthAccountRepository;
import com.habitloop.integration.service.GoogleHealthClient;
import com.habitloop.integration.service.GoogleHealthClient.DailyValue;
import com.habitloop.integration.service.GoogleHealthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GoogleHealthWebhookProcessorTest {

    @Mock private JdbcTemplate jdbc;
    @Mock private TransactionTemplate transactions;
    @Mock private GoogleHealthAccountRepository accounts;
    @Mock private GoogleHealthService googleHealthService;
    @Mock private GoogleHealthClient client;
    @Mock private GoogleHealthActivityPublisher publisher;

    private final GoogleHealthProperties props = new GoogleHealthProperties();
    private GoogleHealthWebhookProcessor processor;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final LocalDate date = LocalDate.of(2026, 11, 20);

    @BeforeEach
    void setUp() {
        props.setEnabled(true);
        processor = new GoogleHealthWebhookProcessor(props, jdbc, transactions, accounts, googleHealthService,
                client, publisher);

        when(transactions.execute(any()))
                .thenAnswer(i -> i.<TransactionCallback<?>>getArgument(0).doInTransaction(mock(TransactionStatus.class)));
        doAnswer(inv -> {
            inv.<Consumer<TransactionStatus>>getArgument(0).accept(mock(TransactionStatus.class));
            return null;
        }).when(transactions).executeWithoutResult(any());
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
    }

    private void stubClaim(String operation) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject("id", UUID.class)).thenReturn(UUID.randomUUID());
        when(rs.getString("health_user_id")).thenReturn("gh1");
        when(rs.getString("data_type")).thenReturn("steps");
        when(rs.getString("operation")).thenReturn(operation);
        when(rs.getObject("civil_date", LocalDate.class)).thenReturn(date);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any()))
                .thenAnswer(i -> List.of(i.<RowMapper<Object>>getArgument(1).mapRow(rs, 0)))
                .thenReturn(List.of());
    }

    @Test
    void fetchesAndEmitsForUpsertNotification() throws Exception {
        stubClaim("UPSERT");
        GoogleHealthAccount account = new GoogleHealthAccount();
        account.setId(UUID.randomUUID());
        account.setTenantId(tenantId);
        account.setUserId(userId);
        account.setHealthUserId("gh1");
        account.setStatus(ConnectionStatus.CONNECTED);
        when(accounts.findByHealthUserIdAndStatus("gh1", ConnectionStatus.CONNECTED)).thenReturn(List.of(account));
        when(googleHealthService.validAccessToken(account)).thenReturn("tok");
        when(client.fetchDailyRollup("tok", "steps", date, date))
                .thenReturn(List.of(new DailyValue(date, new BigDecimal("8000"))));

        processor.drain();

        verify(publisher).publish(eq(tenantId.toString()), eq(userId.toString()), eq("ACTIVITY"),
                eq(new BigDecimal("8000")), eq("steps"), any(), eq("gh1:steps:" + date));
        verify(jdbc).update(contains("processed_at"), any(Object[].class));
    }

    @Test
    void marksDeleteNotificationProcessedWithoutEmitting() throws Exception {
        stubClaim("DELETE");

        processor.drain();

        verify(publisher, never()).publish(any(), any(), any(), any(), any(), any(), any());
        verify(googleHealthService, never()).validAccessToken(any());
        verify(jdbc).update(contains("processed_at"), any(Object[].class));
    }

    @Test
    void doesNothingWhenDisabled() {
        props.setEnabled(false);

        processor.drain();

        verify(transactions, never()).execute(any());
    }
}
