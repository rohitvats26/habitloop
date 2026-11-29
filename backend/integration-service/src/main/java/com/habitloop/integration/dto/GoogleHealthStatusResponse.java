package com.habitloop.integration.dto;

import java.time.OffsetDateTime;

/** Current Google Health connection state for the signed-in user. */
public record GoogleHealthStatusResponse(
        boolean connected,
        String healthUserId,
        String scopes,
        OffsetDateTime connectedAt,
        OffsetDateTime lastSyncAt) {

    public static GoogleHealthStatusResponse notConnected() {
        return new GoogleHealthStatusResponse(false, null, null, null, null);
    }
}
