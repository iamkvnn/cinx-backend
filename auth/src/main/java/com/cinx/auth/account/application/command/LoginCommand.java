package com.cinx.auth.account.application.command;

import com.cinx.auth.shared.domain.Client;

public record LoginCommand(String email, String password, Client client, String deviceName) {
}
