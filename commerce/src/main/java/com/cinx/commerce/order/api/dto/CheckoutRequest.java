package com.cinx.commerce.order.api.dto;

/** `courseIds` names the cart courses to buy; absent or empty means the whole cart. */
public record CheckoutRequest(String voucherCode, java.util.List<String> courseIds) {
}
