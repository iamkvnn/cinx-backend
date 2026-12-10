package com.cinx.auth.google.application;

public record GoogleIdentity(String subject, String email, boolean emailVerified, String name) {
}
