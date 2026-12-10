package com.cinx.notification.auth.application;

import com.cinx.notification.auth.infrastructure.messaging.AuthMailCodeRequestedEvent.Purpose;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AuthMailCodeMessagesTest {

    private final AuthMailCodeMessages messages = new AuthMailCodeMessages();

    @Test
    void verifyInVietnameseCarriesCodeInSubjectAndBody() {
        AuthMailCodeMessages.Mail mail = messages.build(Purpose.VERIFY_EMAIL, "vi", "Nolan", "123456");

        assertThat(mail.subject()).isEqualTo("Mã xác minh Cinx: 123456");
        assertThat(mail.htmlBody()).contains("Xin chào Nolan,", "123456", "10 phút", "bỏ qua email này");
    }

    @Test
    void resetInVietnameseUsesResetSubject() {
        AuthMailCodeMessages.Mail mail = messages.build(Purpose.RESET_PASSWORD, "vi", "Nolan", "654321");

        assertThat(mail.subject()).isEqualTo("Mã đặt lại mật khẩu Cinx: 654321");
        assertThat(mail.htmlBody()).contains("đặt lại mật khẩu", "654321");
    }

    @Test
    void verifyInEnglish() {
        AuthMailCodeMessages.Mail mail = messages.build(Purpose.VERIFY_EMAIL, "en", "Nolan", "123456");

        assertThat(mail.subject()).isEqualTo("Cinx verification code: 123456");
        assertThat(mail.htmlBody()).contains("Hello Nolan,", "expires in 10 minutes", "ignore this email");
    }

    @Test
    void resetInEnglish() {
        AuthMailCodeMessages.Mail mail = messages.build(Purpose.RESET_PASSWORD, "en", "Nolan", "654321");

        assertThat(mail.subject()).isEqualTo("Cinx password reset code: 654321");
        assertThat(mail.htmlBody()).contains("reset your password", "654321");
    }

    @Test
    void displayNameIsEscapedAndBlankNameIsDropped() {
        assertThat(messages.build(Purpose.VERIFY_EMAIL, "en", "<b>x</b>", "123456").htmlBody())
                .contains("Hello &lt;b&gt;x&lt;/b&gt;,").doesNotContain("<b>x</b>");
        assertThat(messages.build(Purpose.VERIFY_EMAIL, "en", " ", "123456").htmlBody()).contains("Hello,");
    }
}
