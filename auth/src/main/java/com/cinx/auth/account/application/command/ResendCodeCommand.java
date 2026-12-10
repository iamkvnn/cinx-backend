package com.cinx.auth.account.application.command;

import com.cinx.auth.account.domain.EmailCodePurpose;

public record ResendCodeCommand(String email, EmailCodePurpose purpose, String locale) {
}
