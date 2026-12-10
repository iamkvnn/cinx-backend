package com.cinx.auth.account.application.command;

import com.cinx.auth.shared.domain.Client;

public record ResetPasswordCommand(String email, String code, String newPassword, Client client, String deviceName) {
}
