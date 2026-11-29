package com.habitloop.integration.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.habitloop.common.exception.BusinessException;
import com.habitloop.integration.config.GoogleHealthProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class GoogleHealthClient {

    private static final Logger log = LoggerFactory.getLogger(GoogleHealthClient.class);

    private final GoogleHealthProperties props;
    private final RestClient http = RestClient.create();

    public GoogleHealthClient(GoogleHealthProperties props) {
        this.props = props;
    }

    public GoogleHealthTokens exchangeCode(String code) {
        MultiValueMap<String, String> form = baseForm();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("redirect_uri", props.getRedirectUri());
        return token(form);
    }

    public GoogleHealthTokens refresh(String refreshToken) {
        MultiValueMap<String, String> form = baseForm();
        form.add("grant_type", "refresh_token");
        form.add("refresh_token", refreshToken);
        return token(form);
    }

    public String fetchHealthUserId(String accessToken) {
        try {
            IdentityResponse res = http.get().uri(props.getApiBase() + "/users/me/identity")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(IdentityResponse.class);
            if (res == null || res.healthUserId() == null || res.healthUserId().isBlank()) {
                throw new BusinessException("GOOGLE_HEALTH_IDENTITY", "Google Health returned no user id");
            }
            return res.healthUserId();
        } catch (RestClientResponseException e) {
            String body = e.getResponseBodyAsString();
            if (e.getStatusCode().value() == 400 && body != null && body.contains("ACCOUNT_NOT_LINKED")) {
                throw new BusinessException("GOOGLE_HEALTH_NOT_LINKED",
                        "Link Google Health in the mobile app first, then reconnect here");
            }
            log.error("Google Health identity call failed: {}", body, e);
            throw new BusinessException("GOOGLE_HEALTH_IDENTITY", "Could not read your Google Health identity");
        } catch (RestClientException e) {
            log.error("Google Health identity call failed", e);
            throw new BusinessException("GOOGLE_HEALTH_IDENTITY", "Could not reach the Google Health API");
        }
    }

    public List<DailyValue> fetchDailyRollup(String accessToken, String dataType, LocalDate start, LocalDate end) {
        DailyRollupRequest body = new DailyRollupRequest(
                new CivilTimeInterval(CivilDateTime.of(start), CivilDateTime.of(end.plusDays(1))), 1, 90);
        String uri = props.getApiBase() + "/users/me/dataTypes/" + dataType + "/dataPoints:dailyRollUp";
        JsonNode res = syncCall(dataType, () -> http.post().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class));
        List<DailyValue> out = new ArrayList<>();
        if (res == null) {
            return out;
        }
        for (JsonNode p : res.path("rollupDataPoints")) {
            LocalDate date = parseCivilDate(p.path("civilStartTime"));
            BigDecimal value = switch (dataType) {
                case "steps" -> asDecimal(p.path("steps").path("countSum"));
                case "heart-rate" -> asDecimal(p.path("heartRate").path("beatsPerMinuteAvg"));
                default -> null;
            };
            if (date != null && value != null) {
                out.add(new DailyValue(date, value));
            }
        }
        return out;
    }

    public List<DailyValue> fetchSleepDaily(String accessToken, LocalDate start, LocalDate end) {
        String filter = "sleep.interval.civil_end_time >= \"" + start + "\" AND sleep.interval.civil_end_time < \""
                + end.plusDays(1) + "\"";
        String path = props.getApiBase() + "/users/me/dataTypes/sleep/dataPoints:reconcile";
        Map<LocalDate, BigDecimal> byDay = new HashMap<>();
        String pageToken = null;
        int pages = 0;
        do {
            // Pass an already-encoded java.net.URI so RestClient doesn't re-encode (and break) the filter.
            String query = "pageSize=25&filter=" + encode(filter)
                    + (pageToken == null ? "" : "&pageToken=" + encode(pageToken));
            java.net.URI uri = java.net.URI.create(path + "?" + query);
            JsonNode res = syncCall("sleep", () -> http.get().uri(uri)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(JsonNode.class));
            if (res == null) {
                break;
            }
            for (JsonNode p : res.path("dataPoints")) {
                JsonNode sleep = p.path("sleep");
                LocalDate date = parseCivilDate(sleep.path("interval").path("civilEndTime"));
                BigDecimal minutes = asDecimal(sleep.path("summary").path("minutesAsleep"));
                if (date != null && minutes != null) {
                    byDay.merge(date, minutes, BigDecimal::add);
                }
            }
            pageToken = res.path("nextPageToken").asText(null);
        } while (pageToken != null && !pageToken.isBlank() && ++pages < 10);

        List<DailyValue> out = new ArrayList<>();
        byDay.forEach((d, v) -> out.add(new DailyValue(d, v)));
        return out;
    }

    private JsonNode syncCall(String what, java.util.function.Supplier<JsonNode> call) {
        try {
            return call.get();
        } catch (RestClientResponseException e) {
            String body = e.getResponseBodyAsString();
            if (e.getStatusCode().value() == 400 && body != null && body.contains("ACCOUNT_NOT_LINKED")) {
                throw new BusinessException("GOOGLE_HEALTH_NOT_LINKED",
                        "Google Health account is not linked; re-link it in the mobile app, then reconnect");
            }
            log.error("Google Health {} call failed: {}", what, body, e);
            throw new BusinessException("GOOGLE_HEALTH_SYNC", "Could not read Google Health " + what + " data");
        } catch (RestClientException e) {
            log.error("Google Health {} call failed", what, e);
            throw new BusinessException("GOOGLE_HEALTH_SYNC", "Could not reach the Google Health API");
        }
    }

    private LocalDate parseCivilDate(JsonNode civilDateTime) {
        JsonNode date = civilDateTime.path("date");
        if (date.hasNonNull("year") && date.hasNonNull("month") && date.hasNonNull("day")) {
            try {
                return LocalDate.of(date.path("year").asInt(), date.path("month").asInt(), date.path("day").asInt());
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private BigDecimal asDecimal(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        if (node.isTextual()) {
            try {
                return new BigDecimal(node.asText().trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    public JsonNode createSubscriber(String adminToken, String projectNumber, String subscriberId,
                                     String endpointUri, String secret, List<String> dataTypes) {
        SubscriberConfig cfg = new SubscriberConfig(dataTypes, "AUTOMATIC");
        CreateSubscriberRequest body = new CreateSubscriberRequest(
                endpointUri, List.of(cfg), new EndpointAuthorization(secret));
        String uri = props.getApiBase() + "/projects/" + projectNumber + "/subscribers?subscriberId=" + subscriberId;
        return subscriberCall("create subscriber", () -> http.post().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class));
    }

    public JsonNode listSubscribers(String adminToken, String projectNumber) {
        String uri = props.getApiBase() + "/projects/" + projectNumber + "/subscribers";
        return subscriberCall("list subscribers", () -> http.get().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .retrieve()
                .body(JsonNode.class));
    }

    public void deleteSubscriber(String adminToken, String projectNumber, String subscriberId) {
        String uri = props.getApiBase() + "/projects/" + projectNumber + "/subscribers/" + subscriberId;
        subscriberCall("delete subscriber", () -> {
            http.method(org.springframework.http.HttpMethod.DELETE).uri(uri)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                    .retrieve()
                    .toBodilessEntity();
            return null;
        });
    }

    private <T> T subscriberCall(String what, java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (RestClientResponseException e) {
            log.error("Google Health {} failed: {}", what, e.getResponseBodyAsString(), e);
            throw new BusinessException("GOOGLE_HEALTH_SUBSCRIBER", "Could not " + what + " with Google Health");
        } catch (RestClientException e) {
            log.error("Google Health {} call failed", what, e);
            throw new BusinessException("GOOGLE_HEALTH_SUBSCRIBER", "Could not reach the Google Health API");
        }
    }

    public void revoke(String token) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("token", token);
        try {
            http.post().uri(props.getRevokeUri())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            log.warn("Google token revoke failed (ignored)", e);
        }
    }

    private GoogleHealthTokens token(MultiValueMap<String, String> form) {
        try {
            TokenResponse res = http.post().uri(props.getTokenUri())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(TokenResponse.class);
            if (res == null || res.accessToken() == null) {
                throw new BusinessException("GOOGLE_TOKEN_ERROR", "Google returned no access token");
            }
            return new GoogleHealthTokens(res.accessToken(), res.refreshToken(), res.expiresIn(), res.scope());
        } catch (RestClientException e) {
            log.error("Google token request failed", e);
            throw new BusinessException("GOOGLE_TOKEN_ERROR", "Could not complete the Google token exchange");
        }
    }

    private MultiValueMap<String, String> baseForm() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", props.getClientId());
        form.add("client_secret", props.getClientSecret());
        return form;
    }

    public record GoogleHealthTokens(String accessToken, String refreshToken, long expiresInSeconds, String scope) {
    }

    public record DailyValue(LocalDate date, BigDecimal value) {
    }

    private record ApiDate(int year, int month, int day) {
        static ApiDate of(LocalDate d) {
            return new ApiDate(d.getYear(), d.getMonthValue(), d.getDayOfMonth());
        }
    }

    private record CivilDateTime(ApiDate date) {
        static CivilDateTime of(LocalDate d) {
            return new CivilDateTime(ApiDate.of(d));
        }
    }

    private record CivilTimeInterval(CivilDateTime start, CivilDateTime end) {
    }

    private record DailyRollupRequest(CivilTimeInterval range, int windowSizeDays, int pageSize) {
    }

    private record SubscriberConfig(List<String> dataTypes, String subscriptionCreatePolicy) {
    }

    private record EndpointAuthorization(String secret) {
    }

    private record CreateSubscriberRequest(String endpointUri, List<SubscriberConfig> subscriberConfigs,
                                           EndpointAuthorization endpointAuthorization) {
    }

    private record TokenResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("refresh_token") String refreshToken,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("scope") String scope) {
    }

    private record IdentityResponse(
            @JsonProperty("healthUserId") String healthUserId,
            @JsonProperty("legacyUserId") String legacyUserId) {
    }
}
