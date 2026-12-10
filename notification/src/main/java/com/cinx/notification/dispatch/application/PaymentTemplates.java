package com.cinx.notification.dispatch.application;

import static com.cinx.notification.dispatch.application.NotificationLinks.*;
import static com.cinx.notification.dispatch.application.TemplateSupport.*;


/** Copy about orders and payments. */
final class PaymentTemplates {
    NotificationMessage paymentSucceeded(String orderId, String formattedPrice, String userName) {
        String price = defaultText(formattedPrice, "0 VND");
        return message(
                NotificationKind.PAYMENT_SUCCEEDED,
                "Thanh toán thành công",
                "Thanh toán cho đơn hàng " + orderId + " (" + price + ") đã được xử lý thành công.",
                "Xác nhận thanh toán - Đơn hàng " + orderId,
                paragraphs(
                        "Xin chào " + defaultText(userName, "bạn") + ",",
                        "CINX đã nhận thanh toán cho đơn hàng \"" + orderId + "\".",
                        "Tổng tiền: " + price + ". Cảm ơn bạn đã mua khóa học."
                ),
                orderId,
                "/orders/" + orderId,
                metadata("orderId", orderId, "totalPrice", price)
        );
    }

    NotificationMessage orderCreated(String orderId) {
        return message(
                NotificationKind.ORDER_CREATED,
                "Đơn hàng đã được tạo",
                "Đơn hàng " + orderId + " đã được tạo thành công.",
                "Đơn hàng đã được tạo - " + orderId,
                paragraphs("Đơn hàng " + orderId + " đã được tạo thành công."),
                orderId,
                "/orders/" + orderId,
                metadata("orderId", orderId)
        );
    }

    NotificationMessage orderCancelled(String orderId, String formattedPrice, String userName) {
        String price = defaultText(formattedPrice, "0 VND");
        return message(
                NotificationKind.ORDER_CANCELLED,
                "Đơn hàng đã bị hủy",
                "Đơn hàng " + orderId + " (" + price + ") đã bị hủy.",
                "Đơn hàng đã bị hủy - " + orderId,
                paragraphs(
                        "Xin chào " + defaultText(userName, "bạn") + ",",
                        "Đơn hàng \"" + orderId + "\" đã bị hủy.",
                        "Tổng tiền: " + price + "."
                ),
                orderId,
                "/orders/" + orderId,
                metadata("orderId", orderId, "totalPrice", price)
        );
    }
}
