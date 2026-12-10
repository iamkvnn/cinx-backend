package com.cinx.auth.account.application.command;

public record RegisterCommand(String email, String password, String displayName, String locale) {
}
