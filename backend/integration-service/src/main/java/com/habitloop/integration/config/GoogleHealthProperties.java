package com.habitloop.integration.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "habitloop.google-health")
public class GoogleHealthProperties {

    private boolean enabled = false;
    private String clientId = "";
    private String clientSecret = "";
    private String redirectUri = "http://localhost:5173/integrations/google-health/callback";
    private String scopes = "https://www.googleapis.com/auth/googlehealth.activity_and_fitness.readonly "
            + "https://www.googleapis.com/auth/googlehealth.sleep.readonly "
            + "https://www.googleapis.com/auth/googlehealth.health_metrics_and_measurements.readonly";
    private String authorizeUri = "https://accounts.google.com/o/oauth2/v2/auth";
    private String tokenUri = "https://oauth2.googleapis.com/token";
    private String revokeUri = "https://oauth2.googleapis.com/revoke";
    private String apiBase = "https://health.googleapis.com/v4";
    private String tokenRefPrefix = "hl/googlehealth";

    private boolean syncEnabled = true;
    private long syncIntervalMs = 3_600_000;
    private int syncLookbackDays = 7;
    private int syncMaxWindowDays = 30;

    private String webhookSecret = "";
    private String projectNumber = "";
    private String subscriberId = "habitloop-wearables";
    private String webhookEndpointUri = "";
    private long webhookDrainMs = 10_000;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = clientId; }
    public String getClientSecret() { return clientSecret; }
    public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }
    public String getRedirectUri() { return redirectUri; }
    public void setRedirectUri(String redirectUri) { this.redirectUri = redirectUri; }
    public String getScopes() { return scopes; }
    public void setScopes(String scopes) { this.scopes = scopes; }
    public String getAuthorizeUri() { return authorizeUri; }
    public void setAuthorizeUri(String authorizeUri) { this.authorizeUri = authorizeUri; }
    public String getTokenUri() { return tokenUri; }
    public void setTokenUri(String tokenUri) { this.tokenUri = tokenUri; }
    public String getRevokeUri() { return revokeUri; }
    public void setRevokeUri(String revokeUri) { this.revokeUri = revokeUri; }
    public String getApiBase() { return apiBase; }
    public void setApiBase(String apiBase) { this.apiBase = apiBase; }
    public String getTokenRefPrefix() { return tokenRefPrefix; }
    public void setTokenRefPrefix(String tokenRefPrefix) { this.tokenRefPrefix = tokenRefPrefix; }
    public boolean isSyncEnabled() { return syncEnabled; }
    public void setSyncEnabled(boolean syncEnabled) { this.syncEnabled = syncEnabled; }
    public long getSyncIntervalMs() { return syncIntervalMs; }
    public void setSyncIntervalMs(long syncIntervalMs) { this.syncIntervalMs = syncIntervalMs; }
    public int getSyncLookbackDays() { return syncLookbackDays; }
    public void setSyncLookbackDays(int syncLookbackDays) { this.syncLookbackDays = syncLookbackDays; }
    public int getSyncMaxWindowDays() { return syncMaxWindowDays; }
    public void setSyncMaxWindowDays(int syncMaxWindowDays) { this.syncMaxWindowDays = syncMaxWindowDays; }
    public String getWebhookSecret() { return webhookSecret; }
    public void setWebhookSecret(String webhookSecret) { this.webhookSecret = webhookSecret; }
    public String getProjectNumber() { return projectNumber; }
    public void setProjectNumber(String projectNumber) { this.projectNumber = projectNumber; }
    public String getSubscriberId() { return subscriberId; }
    public void setSubscriberId(String subscriberId) { this.subscriberId = subscriberId; }
    public String getWebhookEndpointUri() { return webhookEndpointUri; }
    public void setWebhookEndpointUri(String webhookEndpointUri) { this.webhookEndpointUri = webhookEndpointUri; }
    public long getWebhookDrainMs() { return webhookDrainMs; }
    public void setWebhookDrainMs(long webhookDrainMs) { this.webhookDrainMs = webhookDrainMs; }
}
