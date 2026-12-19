package com.cinx.commerce.order.application.command;

/** Checks the learner's cart out; a null or blank voucher code means no voucher, null or empty `courseIds` the whole cart. */
public record CheckoutCommand(String voucherCode, java.util.List<String> courseIds) {
}
