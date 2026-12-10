package com.cinx.auth.account.application.command;

import com.cinx.auth.shared.domain.Client;

public record VerifyEmailCommand(String email, String code, Client client, String deviceName) {
}
