package com.cinx.auth.session.application;

import com.cinx.auth.shared.domain.Client;

import java.util.List;

public record StartSessionCommand(String accountId, Client client, String deviceName, String acr, List<String> amr) {
}
