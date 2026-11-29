package com.habitloop.integration.service;

import com.habitloop.common.exception.BusinessException;
import com.habitloop.integration.config.GoogleHealthProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class GoogleHealthSubscriptionServiceTest {

    @Mock private GoogleHealthClient client;

    private final GoogleHealthProperties props = new GoogleHealthProperties();
    private GoogleHealthSubscriptionService service;

    @BeforeEach
    void setUp() {
        service = new GoogleHealthSubscriptionService(props, client);
    }

    @Test
    void createSubscriberSendsConfiguredValuesAndAllDataTypes() {
        props.setProjectNumber("123456789");
        props.setSubscriberId("habitloop-wearables");
        props.setWebhookEndpointUri("https://app.example.com/api/webhooks/google-health");
        props.setWebhookSecret("Bearer s3cr3t");

        service.createSubscriber("admin-token");

        verify(client).createSubscriber(eq("admin-token"), eq("123456789"), eq("habitloop-wearables"),
                eq("https://app.example.com/api/webhooks/google-health"), eq("Bearer s3cr3t"),
                eq(List.of("steps", "sleep", "heart-rate")));
    }

    @Test
    void createSubscriberRequiresConfig() {
        // project number blank
        assertThatThrownBy(() -> service.createSubscriber("admin-token"))
                .isInstanceOf(BusinessException.class);
    }
}
