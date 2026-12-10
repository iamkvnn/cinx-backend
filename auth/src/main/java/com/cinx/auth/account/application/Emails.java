package com.cinx.auth.account.application;

import java.util.Locale;

/** BR-OA-01: an email is the same address however it is cased or padded. */
public final class Emails {
    private Emails() {
    }

    public static String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }
}
