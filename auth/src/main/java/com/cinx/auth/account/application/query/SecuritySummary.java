package com.cinx.auth.account.application.query;

public record SecuritySummary(String email, boolean hasPassword, boolean googleLinked, boolean totpEnabled,
                              boolean totpRequired, int recoveryCodesLeft) {
}
