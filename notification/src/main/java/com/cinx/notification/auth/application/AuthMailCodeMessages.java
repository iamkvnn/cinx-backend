package com.cinx.notification.auth.application;

import com.cinx.notification.auth.infrastructure.messaging.AuthMailCodeRequestedEvent.Purpose;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/** Subject and HTML body of the verification and reset code mails, in vi and en. */
@Component
public class AuthMailCodeMessages {

    public static final int VALID_MINUTES = 10;

    public record Mail(String subject, String htmlBody) {
    }

    public Mail build(Purpose purpose, String locale, String displayName, String code) {
        boolean en = "en".equalsIgnoreCase(locale);
        boolean verify = purpose == Purpose.VERIFY_EMAIL;
        String subject = en
                ? (verify ? "Cinx verification code: " : "Cinx password reset code: ") + code
                : (verify ? "Mã xác minh Cinx: " : "Mã đặt lại mật khẩu Cinx: ") + code;
        String greeting = greeting(en, displayName);
        String intro = en
                ? (verify ? "Use this code to verify your email address:" : "Use this code to reset your password:")
                : (verify ? "Dùng mã này để xác minh địa chỉ email của bạn:" : "Dùng mã này để đặt lại mật khẩu của bạn:");
        String expiry = en
                ? "The code expires in " + VALID_MINUTES + " minutes. If you didn't ask for it, ignore this email."
                : "Mã hết hạn sau " + VALID_MINUTES + " phút. Nếu bạn không yêu cầu, hãy bỏ qua email này.";
        String share = en ? "Never share this code with anyone." : "Đừng chia sẻ mã này với bất kỳ ai.";
        String body = "<p>" + greeting + "</p>"
                + "<p>" + intro + "</p>"
                + "<p style=\"font-size:32px;font-weight:700;letter-spacing:8px;margin:24px 0;color:#4f46e5\">"
                + HtmlUtils.htmlEscape(code) + "</p>"
                + "<p>" + expiry + "</p>"
                + "<p>" + share + "</p>";
        return new Mail(subject, body);
    }

    private String greeting(boolean en, String displayName) {
        boolean named = displayName != null && !displayName.isBlank();
        String name = named ? " " + HtmlUtils.htmlEscape(displayName.trim()) : "";
        return (en ? "Hello" : "Xin chào") + name + ",";
    }
}
