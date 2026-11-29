package com.habitloop.activity.dto;

import java.time.LocalDate;

/**
 * One day in a habit's history. {@code status} is one of DONE, PARTIAL, MISSED or PENDING
 * (today, not yet complete). Rest days and paused days are omitted from the history.
 */
public record HabitDayStatus(LocalDate date, String status, int count, int target) {
}
