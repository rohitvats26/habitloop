package com.habitloop.integration.dto;

/** The Google OAuth authorize URL the frontend should redirect the user to. */
public record GoogleHealthAuthorizeResponse(String authorizeUrl) {
}
