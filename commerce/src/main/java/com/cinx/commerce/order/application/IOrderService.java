package com.cinx.commerce.order.application;

import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.commerce.order.application.command.CheckoutCommand;
import com.cinx.commerce.order.application.query.OrderView;

import java.util.List;

public interface IOrderService {
    OrderView checkout(String userId, String idempotencyKey, CheckoutCommand command);

    /** One page of the user's orders, newest first. */
    PageResult<OrderView> findAll(String userId, PageQuery query);

    OrderView findById(String userId, String orderId);

    OrderView findByIdAny(String orderId);

    /** Cancels the caller's own PENDING order; the voucher use stays consumed. */
    OrderView cancel(String userId, String orderId);
}
