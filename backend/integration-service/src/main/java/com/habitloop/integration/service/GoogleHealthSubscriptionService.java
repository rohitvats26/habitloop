package com.habitloop.integration.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.habitloop.common.exception.BusinessException;
import com.habitloop.integration.config.GoogleHealthProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

@Service
public class GoogleHealthSubscriptionService {

    private static final Logger log = LoggerFactory.getLogger(GoogleHealthSubscriptionService.class);

    private final GoogleHealthProperties props;
    private final GoogleHealthClient client;

    public GoogleHealthSubscriptionService(GoogleHealthProperties props, GoogleHealthClient client) {
        this.props = props;
        this.client = client;
    }

    public JsonNode createSubscriber(String adminToken) {
        requireConfig();
        List<String> dataTypes = Arrays.stream(GoogleHealthDataType.values()).map(t -> t.googleType).toList();
        log.info("Creating Google Health subscriber {} for project {} -> {}",
                props.getSubscriberId(), props.getProjectNumber(), props.getWebhookEndpointUri());
        return client.createSubscriber(adminToken, props.getProjectNumber(), props.getSubscriberId(),
                props.getWebhookEndpointUri(), props.getWebhookSecret(), dataTypes);
    }

    public JsonNode listSubscribers(String adminToken) {
        requireProject();
        return client.listSubscribers(adminToken, props.getProjectNumber());
    }

    public void deleteSubscriber(String adminToken) {
        requireProject();
        client.deleteSubscriber(adminToken, props.getProjectNumber(), props.getSubscriberId());
    }

    private void requireConfig() {
        requireProject();
        if (props.getWebhookEndpointUri().isBlank() || props.getWebhookSecret().isBlank()) {
            throw new BusinessException("GOOGLE_HEALTH_NOT_CONFIGURED",
                    "Google Health webhook endpoint URI and secret must be configured");
        }
    }

    private void requireProject() {
        if (props.getProjectNumber().isBlank()) {
            throw new BusinessException("GOOGLE_HEALTH_NOT_CONFIGURED",
                    "Google Health project number must be configured");
        }
    }
}
