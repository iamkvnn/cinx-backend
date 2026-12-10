package com.cinx.auth.mfa.application;

public record TotpSetupView(String secret, String otpauthUri) {
}
