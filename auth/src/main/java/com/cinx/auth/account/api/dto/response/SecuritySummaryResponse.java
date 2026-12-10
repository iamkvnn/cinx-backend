package com.cinx.auth.account.api.dto.response;

public record SecuritySummaryResponse(String email, boolean hasPassword, boolean googleLinked, boolean totpEnabled,
                                      boolean totpRequired, int recoveryCodesLeft) {
}
