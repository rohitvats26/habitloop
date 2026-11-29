package com.habitloop.integration.dto;

import jakarta.validation.constraints.NotBlank;

/** OAuth authorization code the frontend received on the Google redirect. */
public record GoogleHealthCallbackRequest(@NotBlank String code) {
}
