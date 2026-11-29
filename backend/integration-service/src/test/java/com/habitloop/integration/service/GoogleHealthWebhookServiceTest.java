package com.habitloop.integration.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.habitloop.common.exception.InvalidRequestException;
import com.habitloop.common.exception.UnauthorizedException;
import com.habitloop.integration.config.GoogleHealthProperties;
import com.habitloop.integration.service.GoogleHealthWebhookService.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class GoogleHealthWebhookServiceTest {

    private static final String SECRET = "Bearer s3cr3t-token";

    private JdbcTemplate jdbc;
    private GoogleHealthWebhookService service;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        GoogleHealthProperties props = new GoogleHealthProperties();
        props.setWebhookSecret(SECRET);
        service = new GoogleHealthWebhookService(props, jdbc, new ObjectMapper());
    }

    @Test
    void rejectsMissingOrWrongAuthorization() {
        assertThatThrownBy(() -> service.ingest(null, null, "[]"))
                .isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> service.ingest("Bearer wrong", null, "[]"))
                .isInstanceOf(UnauthorizedException.class);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void answersVerificationHandshake() {
        Result result = service.ingest(SECRET, null, "{\"type\":\"verification\"}");

        assertThat(result).isEqualTo(Result.VERIFICATION);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void storesNotificationsFromArray() {
        String body = "[{\"data\":{\"healthUserId\":\"gh1\",\"dataType\":\"steps\",\"operation\":\"UPSERT\","
                + "\"intervals\":[{\"civilIso8601TimeInterval\":\"2026-03-07T17:29:00\"}]}}]";

        Result result = service.ingest(SECRET, "sig", body);

        assertThat(result).isEqualTo(Result.ACCEPTED);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(anyString(), args.capture());
        Object[] values = args.getValue();
        assertThat(values[1]).isEqualTo("gh1");
        assertThat(values[2]).isEqualTo("steps");
        assertThat(values[3]).isEqualTo("UPSERT");
        assertThat(values[4]).isEqualTo(LocalDate.of(2026, 3, 7));
    }

    @Test
    void rejectsNonArrayNonVerificationPayload() {
        assertThatThrownBy(() -> service.ingest(SECRET, null, "{\"foo\":\"bar\"}"))
                .isInstanceOf(InvalidRequestException.class);
    }
}
