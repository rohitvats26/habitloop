package com.habitloop.integration.service;

import java.util.Optional;

public enum GoogleHealthDataType {

    STEPS("steps", "ACTIVITY", "steps"),
    SLEEP("sleep", "SLEEP", "minutes"),
    HEART_RATE("heart-rate", "HEART_RATE", "bpm");

    public final String googleType;
    public final String activityType;
    public final String unit;

    GoogleHealthDataType(String googleType, String activityType, String unit) {
        this.googleType = googleType;
        this.activityType = activityType;
        this.unit = unit;
    }

    public static Optional<GoogleHealthDataType> byGoogleType(String googleType) {
        for (GoogleHealthDataType t : values()) {
            if (t.googleType.equals(googleType)) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }
}
