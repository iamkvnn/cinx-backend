package com.cinx.commerce.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cinx.commerce.AbstractMySqlContainerTest;
import com.cinx.commerce.cart.application.CartService;
import com.cinx.commerce.catalog.domain.SellableCourse;
import com.cinx.commerce.catalog.domain.SellableCourseRepository;
import com.cinx.commerce.order.application.OrderService;
import com.cinx.commerce.order.application.PayableOrders;
import com.cinx.commerce.order.application.command.CheckoutCommand;
import com.cinx.commerce.order.application.query.OrderView;
import com.cinx.commerce.order.domain.OrderStatus;
import com.cinx.commerce.payment.application.OrderPaymentProvider;
import com.cinx.commerce.payment.application.OrderPaymentService;
import com.cinx.commerce.payment.application.PaymentCallbackService;
import com.cinx.commerce.payment.application.ProviderPayment;
import com.cinx.commerce.payment.application.SettlementOutcome;
import com.cinx.commerce.payment.domain.PaymentAttemptRepository;
import com.cinx.commerce.payment.domain.PaymentClient;
import com.cinx.commerce.payment.domain.PaymentProviderName;
import com.cinx.commerce.payment.domain.PaymentRepository;
import com.cinx.commerce.shared.domain.DiscountType;
import com.cinx.commerce.subscription.application.BillingCustomers;
import com.cinx.commerce.voucher.application.VoucherService;
import com.cinx.commerce.voucher.application.command.CreateVoucherCommand;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Voucher rules, partial checkout, per-line paid amounts, payment links per app and a gateway callback that arrives
 * late or twice, over real MySQL. Each test reads the order, the cart and the voucher back after the call.
 */
class OrderVoucherPaymentIT extends AbstractMySqlContainerTest {
    @Autowired CartService cart;
    @Autowired OrderService orders;
    @Autowired VoucherService vouchers;
    @Autowired SellableCourseRepository courses;
    @Autowired PayableOrders payableOrders;
    @Autowired PaymentAttemptRepository attempts;
    @Autowired PaymentRepository payments;
    @Autowired PaymentCallbackService callbacks;
    @Autowired Clock clock;
    @Autowired TransactionOperations transactions;
    @Autowired BillingCustomers customers;

    @Test
    @Tag("TC-COM-03-01")
    void aPercentVoucherIsCappedByItsMaximumDiscount() {
        String user = id("user");
        cart.add(user, sellable("400000"));
        String code = voucher(DiscountType.PERCENT, "50", "50000", "0", 1, 10, 1, false, -1, 30);

        OrderView order = orders.checkout(user, id("key"), new CheckoutCommand(code, null));

        assertThat(order.discountAmount()).isEqualByComparingTo("50000");
        assertThat(order.totalAmount()).isEqualByComparingTo("350000");
        assertThat(orders.findById(user, order.id()).totalAmount()).isEqualByComparingTo("350000");
        assertThat(vouchers.findByCode(code).usedCount()).isEqualTo(1);
    }

    @Test
    @Tag("TC-COM-04-04")
    void aFixedVoucherNeverDiscountsMoreThanTheCartAndAFreeOrderIsPaidAtOnce() {
        String user = id("user");
        String course = sellable("100000");
        cart.add(user, course);
        String code = voucher(DiscountType.FIXED, "1000000", null, "0", 1, 10, 1, false, -1, 30);

        OrderView order = orders.checkout(user, id("key"), new CheckoutCommand(code, null));
        OrderView stored = orders.findById(user, order.id());

        assertThat(stored.discountAmount()).isEqualByComparingTo("100000");
        assertThat(stored.totalAmount()).isEqualByComparingTo("0");
        assertThat(stored.status()).isEqualTo(OrderStatus.PAID);
        assertThat(stored.paidAt()).isNotNull();
        assertThat(stored.items()).extracting(OrderView.Item::paidAmount).allSatisfy(paid -> assertThat(paid).isEqualByComparingTo("0"));
        assertThat(cart.findAll(user)).isEmpty();
    }

    @Test
    @Tag("TC-COM-03-01")
    void theDiscountIsSharedAcrossTheLinesAndTheLinesAddUpToTheTotal() {
        String user = id("user");
        String big = sellable("300000");
        String small = sellable("100000");
        cart.add(user, big);
        cart.add(user, small);
        String code = voucher(DiscountType.FIXED, "100000", null, "0", 1, 10, 1, false, -1, 30);

        OrderView order = orders.findById(user, orders.checkout(user, id("key"), new CheckoutCommand(code, null)).id());

        assertThat(order.items()).hasSize(2);
        BigDecimal paid = order.items().stream().map(OrderView.Item::paidAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(paid).isEqualByComparingTo(order.totalAmount()).isEqualByComparingTo("300000");
        assertThat(order.items()).allSatisfy(item -> assertThat(item.paidAmount()).isLessThanOrEqualTo(item.price()));
    }

    @Test
    @Tag("TC-COM-03-02")
    void aVoucherBelowItsMinimumPurchaseIsRefusedAndNothingIsCreated() {
        String user = id("user");
        cart.add(user, sellable("100000"));
        String code = voucher(DiscountType.FIXED, "20000", null, "500000", 1, 10, 1, false, -1, 30);

        assertThatThrownBy(() -> orders.checkout(user, id("key"), new CheckoutCommand(code, null)))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.VOUCHER_MIN_PURCHASE_NOT_MET);

        assertThat(orders.findAll(user, new com.cinx.common.paging.PageQuery(1, 10, null)).content()).isEmpty();
        assertThat(cart.findAll(user)).hasSize(1);
        assertThat(vouchers.findByCode(code).usedCount()).isZero();
    }

    @Test
    @Tag("TC-COM-03-02")
    void anExpiredNotYetValidOrDeactivatedVoucherIsRefused() {
        String user = id("user");
        cart.add(user, sellable("100000"));
        String expired = voucher(DiscountType.FIXED, "10000", null, "0", 1, 10, 1, false, -10, -1);
        String future = voucher(DiscountType.FIXED, "10000", null, "0", 1, 10, 1, false, 1, 10);
        String off = voucher(DiscountType.FIXED, "10000", null, "0", 1, 10, 1, false, -1, 30);
        vouchers.setActive(off, false);

        assertThat(codeOf(user, expired)).isEqualTo(ErrorCode.VOUCHER_EXPIRED);
        assertThat(codeOf(user, future)).isEqualTo(ErrorCode.VOUCHER_NOT_ACTIVE);
        assertThat(codeOf(user, off)).isEqualTo(ErrorCode.VOUCHER_NOT_ACTIVE);
        assertThat(cart.findAll(user)).hasSize(1);
    }

    @Test
    @Tag("TC-COM-03-02")
    void theTotalUsageLimitStopsTheNextLearnerAndTheCountStaysAtTheLimit() {
        String code = voucher(DiscountType.FIXED, "10000", null, "0", 1, 1, 1, false, -1, 30);
        String first = id("user");
        String second = id("user");
        cart.add(first, sellable("100000"));
        cart.add(second, sellable("100000"));

        orders.checkout(first, id("key"), new CheckoutCommand(code, null));

        assertThat(codeOf(second, code)).isEqualTo(ErrorCode.VOUCHER_OUT_OF_STOCK);
        assertThat(vouchers.findByCode(code).usedCount()).isEqualTo(1);
        assertThat(cart.findAll(second)).hasSize(1);
    }

    @Test
    @Tag("TC-COM-03-02")
    void thePerLearnerLimitHoldsEvenAfterTheOrderIsCancelled() {
        String user = id("user");
        String code = voucher(DiscountType.FIXED, "10000", null, "0", 1, 5, 1, false, -1, 30);
        cart.add(user, sellable("100000"));
        OrderView first = orders.checkout(user, id("key"), new CheckoutCommand(code, null));
        orders.cancel(user, first.id());
        cart.add(user, sellable("100000"));

        assertThat(codeOf(user, code)).isEqualTo(ErrorCode.VOUCHER_INVALID);
        assertThat(vouchers.findByCode(code).usedCount()).isEqualTo(1);
    }

    @Test
    @Tag("TC-COM-08-01")
    void buyingOneCourseOfTwoKeepsTheOtherInTheCartAndTheVoucherCountsOnlyTheFirst() {
        String user = id("user");
        String a = sellable("300000");
        String b = sellable("200000");
        cart.add(user, a);
        cart.add(user, b);
        String code = voucher(DiscountType.FIXED, "50000", null, "0", 1, 10, 1, false, -1, 30);

        OrderView order = orders.checkout(user, id("key"), new CheckoutCommand(code, List.of(a)));
        OrderView stored = orders.findById(user, order.id());

        assertThat(stored.items()).extracting(OrderView.Item::courseId).containsExactly(a);
        assertThat(stored.originalAmount()).isEqualByComparingTo("300000");
        assertThat(stored.totalAmount()).isEqualByComparingTo("250000");
        assertThat(cart.courseIdsOf(user)).containsExactly(b);
    }

    @Test
    @Tag("TC-COM-08-02")
    void aCourseOutsideTheCartIsRefusedAndTheCartIsUntouched() {
        String user = id("user");
        String inCart = sellable("100000");
        cart.add(user, inCart);

        assertThatThrownBy(() -> orders.checkout(user, id("key"), new CheckoutCommand(null, List.of(sellable("100000")))))
                .isInstanceOf(BadRequestException.class);

        assertThat(cart.courseIdsOf(user)).containsExactly(inCart);
        assertThat(orders.findAll(user, new com.cinx.common.paging.PageQuery(1, 10, null)).content()).isEmpty();
    }

    @Test
    @Tag("TC-COM-05-01")
    void aPaymentLinkIsReusedByTheSameAppAndNotByTheOther() {
        FakeProvider gateway = new FakeProvider();
        OrderPaymentService payment = paymentService(gateway);
        String user = id("user");
        cart.add(user, sellable("200000"));
        OrderView order = orders.checkout(user, id("key"), new CheckoutCommand(null, null));

        var web = payment.createPayment(user, order.id(), PaymentProviderName.MOMO, PaymentClient.WEB, "1.1.1.1", null);
        var webAgain = payment.createPayment(user, order.id(), PaymentProviderName.MOMO, PaymentClient.WEB, "1.1.1.1", null);
        var mobile = payment.createPayment(user, order.id(), PaymentProviderName.MOMO, PaymentClient.MOBILE, "1.1.1.1", null);

        assertThat(webAgain.paymentUrl()).isEqualTo(web.paymentUrl());
        assertThat(mobile.paymentUrl()).isNotEqualTo(web.paymentUrl());
        assertThat(gateway.requests).hasSize(2);
        assertThat(gateway.requests).extracting(OrderPaymentProvider.PaymentRequest::client)
                .containsExactly(PaymentClient.WEB, PaymentClient.MOBILE);
        assertThat(attempts.findLiveAttempt(order.id(), PaymentProviderName.MOMO, PaymentClient.WEB, LocalDateTime.now(clock)))
                .isPresent();
    }

    @Test
    @Tag("TC-COM-05-02")
    void anotherLearnerCannotGetAPaymentLinkForTheOrder() {
        FakeProvider gateway = new FakeProvider();
        OrderPaymentService payment = paymentService(gateway);
        String user = id("user");
        cart.add(user, sellable("200000"));
        OrderView order = orders.checkout(user, id("key"), new CheckoutCommand(null, null));

        assertThatThrownBy(() -> payment.createPayment(id("other"), order.id(), PaymentProviderName.MOMO, PaymentClient.WEB, "1.1.1.1", null))
                .isInstanceOf(com.cinx.common.exception.NotFoundException.class);

        assertThat(gateway.requests).isEmpty();
    }

    @Test
    @Tag("TC-COM-05-03")
    void aSettledPaymentMarksTheOrderPaidOnceAndARepeatedNoticeChangesNothing() {
        FakeProvider gateway = new FakeProvider();
        String user = id("user");
        OrderView order = pendingOrder(user, "200000");
        String reference = linkFor(gateway, user, order.id());
        String event = id("event");

        SettlementOutcome applied = callbacks.settle(PaymentProviderName.MOMO, new ProviderPayment(reference, event, new BigDecimal("200000"), true));
        SettlementOutcome repeated = callbacks.settle(PaymentProviderName.MOMO, new ProviderPayment(reference, event, new BigDecimal("200000"), true));

        assertThat(applied).isEqualTo(SettlementOutcome.APPLIED);
        assertThat(repeated).isEqualTo(SettlementOutcome.DUPLICATE);
        assertThat(orders.findById(user, order.id()).status()).isEqualTo(OrderStatus.PAID);
        assertThat(payments.existsByProviderAndProviderEventId(PaymentProviderName.MOMO.name(), event)).isTrue();
    }

    @Test
    @Tag("TC-COM-05-03")
    void aPaymentOfTheWrongAmountDoesNotPayTheOrder() {
        FakeProvider gateway = new FakeProvider();
        String user = id("user");
        OrderView order = pendingOrder(user, "200000");
        String reference = linkFor(gateway, user, order.id());
        String event = id("event");

        SettlementOutcome outcome = callbacks.settle(PaymentProviderName.MOMO, new ProviderPayment(reference, event, new BigDecimal("1000"), true));

        assertThat(outcome).isEqualTo(SettlementOutcome.AMOUNT_MISMATCH);
        assertThat(orders.findById(user, order.id()).status()).isEqualTo(OrderStatus.PENDING);
        assertThat(payments.existsByProviderAndProviderEventId(PaymentProviderName.MOMO.name(), event)).isFalse();
    }

    @Test
    @Tag("TC-COM-05-03")
    void aNoticeThatArrivesAfterTheOrderWasCancelledGrantsNothing() {
        FakeProvider gateway = new FakeProvider();
        String user = id("user");
        OrderView order = pendingOrder(user, "200000");
        String reference = linkFor(gateway, user, order.id());
        orders.cancel(user, order.id());
        String event = id("event");

        SettlementOutcome outcome = callbacks.settle(PaymentProviderName.MOMO, new ProviderPayment(reference, event, new BigDecimal("200000"), true));

        assertThat(outcome).isEqualTo(SettlementOutcome.ORDER_CANCELLED);
        assertThat(orders.findById(user, order.id()).status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(payments.existsByProviderAndProviderEventId(PaymentProviderName.MOMO.name(), event)).isFalse();
    }

    @Test
    @Tag("TC-COM-05-03")
    void aNoticeForAnUnknownReferenceIsNotFound() {
        assertThat(callbacks.settle(PaymentProviderName.MOMO, new ProviderPayment(id("unknown"), id("event"), BigDecimal.TEN, true)))
                .isEqualTo(SettlementOutcome.NOT_FOUND);
    }

    private OrderView pendingOrder(String user, String price) {
        cart.add(user, sellable(price));
        return orders.checkout(user, id("key"), new CheckoutCommand(null, null));
    }

    private String linkFor(FakeProvider gateway, String user, String orderId) {
        paymentService(gateway).createPayment(user, orderId, PaymentProviderName.MOMO, PaymentClient.WEB, "1.1.1.1", null);
        return gateway.requests.get(gateway.requests.size() - 1).reference();
    }

    private OrderPaymentService paymentService(FakeProvider gateway) {
        return new OrderPaymentService(payableOrders, attempts, List.of(gateway), clock, transactions, customers);
    }

    private ErrorCode codeOf(String user, String code) {
        try {
            orders.checkout(user, id("key"), new CheckoutCommand(code, null));
        } catch (BadRequestException refused) {
            return refused.getErrorCode();
        }
        throw new AssertionError("The voucher " + code + " was accepted");
    }

    private String voucher(DiscountType type, String value, String max, String minAmount, int minItems, long total,
                           long perUser, boolean firstPurchaseOnly, int fromDays, int toDays) {
        String code = "IT" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        LocalDateTime now = LocalDateTime.now();
        vouchers.create(new CreateVoucherCommand(code, type, new BigDecimal(value), max == null ? null : new BigDecimal(max),
                new BigDecimal(minAmount), minItems - 1, total, perUser, firstPurchaseOnly,
                now.plusDays(fromDays).minusHours(1), now.plusDays(toDays)));
        return code;
    }

    private String sellable(String price) {
        String courseId = id("course");
        courses.save(SellableCourse.builder().courseId(courseId).title("IT course").price(new BigDecimal(price))
                .instructorId(id("instructor")).sellable(true).updatedAt(LocalDateTime.now()).build());
        return courseId;
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    /** A gateway that answers at once with a link that is different each time and remembers every request it got. */
    private static final class FakeProvider implements OrderPaymentProvider {
        final List<PaymentRequest> requests = new ArrayList<>();

        @Override public PaymentProviderName name() { return PaymentProviderName.MOMO; }
        @Override public boolean available() { return true; }
        @Override public Duration lifetime() { return Duration.ofMinutes(15); }
        @Override public boolean accepts(BigDecimal amount) { return true; }

        @Override
        public CreatedPayment create(PaymentRequest request) {
            requests.add(request);
            return new CreatedPayment("https://pay.test/" + request.client() + "/" + request.reference());
        }
    }
}
