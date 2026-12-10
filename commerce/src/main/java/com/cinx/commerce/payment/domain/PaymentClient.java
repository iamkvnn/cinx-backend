package com.cinx.commerce.payment.domain;

/** The app a learner pays from; it decides where the gateway sends them back to. */
public enum PaymentClient {
    WEB, MOBILE;

    /** The mobile app has one landing route that hands the result back to the app; the web keeps a path per outcome. */
    public String returnUrl(String frontendBaseUrl, String orderId, String webPath) {
        return this == MOBILE ? frontendBaseUrl + "/payment/app-return?orderId=" + orderId : frontendBaseUrl + webPath;
    }
}
