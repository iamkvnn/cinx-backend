package com.cinx.commerce.cart.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cinx.commerce.AbstractMySqlContainerTest;
import com.cinx.commerce.cart.application.query.CartItemView;
import com.cinx.commerce.catalog.domain.SellableCourse;
import com.cinx.commerce.catalog.domain.SellableCourseRepository;
import com.cinx.commerce.order.application.OrderService;
import com.cinx.commerce.order.application.command.CheckoutCommand;
import com.cinx.commerce.order.application.query.OrderView;
import com.cinx.commerce.order.domain.OrderStatus;
import com.cinx.commerce.shared.domain.DiscountType;
import com.cinx.commerce.voucher.application.VoucherService;
import com.cinx.commerce.voucher.application.command.CreateVoucherCommand;
import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Cart and order rules that hang on the course catalog and on ownership, over real MySQL: a course that stops being
 * sold, a course already bought, and cancelling an order. A voucher covering the whole price stands in for a payment.
 */
class CartAndOrderRulesIT extends AbstractMySqlContainerTest {
    @Autowired CartService cart;
    @Autowired OrderService orders;
    @Autowired VoucherService vouchers;
    @Autowired SellableCourseRepository courses;

    @Test
    @Tag("TC-COM-02-02")
    void aCourseNoLongerOnSaleStaysInTheCartMarkedUnsellableInsteadOfBreakingTheList() {
        String user = id("user");
        String kept = sellable("100000");
        String withdrawn = sellable("200000");
        cart.add(user, kept);
        cart.add(user, withdrawn);

        setSellable(withdrawn, false);

        List<CartItemView> items = cart.findAll(user);
        assertThat(items).hasSize(2);
        assertThat(items).filteredOn(item -> item.courseId().equals(withdrawn)).singleElement()
                .satisfies(item -> assertThat(item.sellable()).isFalse());
        assertThat(items).filteredOn(item -> item.courseId().equals(kept)).singleElement()
                .satisfies(item -> assertThat(item.sellable()).isTrue());
    }

    @Test
    @Tag("TC-COM-02-02")
    void checkoutRefusesTheWholeCartWhileOneCourseIsUnsellableAndKeepsTheCart() {
        String user = id("user");
        String kept = sellable("100000");
        String withdrawn = sellable("200000");
        cart.add(user, kept);
        cart.add(user, withdrawn);
        setSellable(withdrawn, false);

        assertThatThrownBy(() -> orders.checkout(user, id("key"), new CheckoutCommand(null, null)))
                .isInstanceOfSatisfying(BadRequestException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.COURSE_UNAVAILABLE_FOR_PURCHASE));
        assertThat(cart.findAll(user)).hasSize(2);

        OrderView order = orders.checkout(user, id("key"), new CheckoutCommand(null, List.of(kept)));
        assertThat(order.items()).extracting(OrderView.Item::courseId).containsExactly(kept);
        assertThat(cart.findAll(user)).extracting(CartItemView::courseId).containsExactly(withdrawn);
    }

    @Test
    @Tag("TC-COM-02-01")
    void addingAnUnsellableOrUnknownCourseIsRefusedAndAnAddedOneCannotBeAddedTwice() {
        String user = id("user");
        String off = sellable("100000");
        setSellable(off, false);
        String on = sellable("100000");

        assertThatThrownBy(() -> cart.add(user, off)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> cart.add(user, "missing-" + UUID.randomUUID())).isInstanceOf(BadRequestException.class);
        cart.add(user, on);
        assertThatThrownBy(() -> cart.add(user, on)).isInstanceOf(AlreadyExistException.class);
        assertThat(cart.findAll(user)).hasSize(1);
    }

    @Test
    @Tag("TC-COM-02-01")
    void aCourseAlreadyBoughtCannotBeAddedAgainAndRemovingFromAnotherLearnersCartIsNotFound() {
        String user = id("user");
        String course = sellable("100000");
        cart.add(user, course);
        OrderView paid = orders.checkout(user, id("key"), new CheckoutCommand(freeVoucher(), null));
        assertThat(paid.status()).isEqualTo(OrderStatus.PAID);

        assertThatThrownBy(() -> cart.add(user, course))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.COURSE_ALREADY_OWNED));
        String other = id("other");
        cart.add(other, course);
        assertThatThrownBy(() -> cart.remove(user, course)).isInstanceOf(NotFoundException.class);
        assertThat(cart.findAll(other)).hasSize(1);
    }

    @Test
    @Tag("TC-COM-06-01")
    void aCancelledOrderFreesTheCourseToBeBoughtAgainAndTheOrderStaysCancelled() {
        String user = id("user");
        String course = sellable("100000");
        cart.add(user, course);
        OrderView order = orders.checkout(user, id("key"), new CheckoutCommand(null, null));

        OrderView cancelled = orders.cancel(user, order.id());

        assertThat(cancelled.status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(orders.findById(user, order.id()).status()).isEqualTo(OrderStatus.CANCELLED);
        cart.add(user, course);
        assertThat(cart.findAll(user)).hasSize(1);
        assertThatThrownBy(() -> orders.cancel(user, order.id())).isInstanceOf(BadRequestException.class);
    }

    @Test
    @Tag("TC-COM-06-02")
    void aPaidOrderCannotBeCancelledAndAnotherLearnerSeesItAsMissing() {
        String user = id("user");
        cart.add(user, sellable("100000"));
        OrderView paid = orders.checkout(user, id("key"), new CheckoutCommand(freeVoucher(), null));

        assertThatThrownBy(() -> orders.cancel(user, paid.id())).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> orders.cancel(id("intruder"), paid.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> orders.findById(id("intruder"), paid.id())).isInstanceOf(NotFoundException.class);
        assertThat(orders.findById(user, paid.id()).status()).isEqualTo(OrderStatus.PAID);
    }

    @Test
    @Tag("TC-COM-06-01")
    void cancellingKeepsTheVoucherUseConsumed() {
        String user = id("user");
        cart.add(user, sellable("100000"));
        String code = voucher("10000", 1);
        OrderView order = orders.checkout(user, id("key"), new CheckoutCommand(code, null));
        assertThat(vouchers.findByCode(code).usedCount()).isEqualTo(1);

        orders.cancel(user, order.id());

        assertThat(vouchers.findByCode(code).usedCount()).isEqualTo(1);
    }

    private String freeVoucher() {
        return voucher("100000000", 1);
    }

    private String voucher(String fixedValue, int perUser) {
        String code = "IT" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        LocalDateTime now = LocalDateTime.now();
        vouchers.create(new CreateVoucherCommand(code, DiscountType.FIXED, new BigDecimal(fixedValue), null, BigDecimal.ZERO, 0,
                10, perUser, false, now.minusHours(1), now.plusDays(30)));
        return code;
    }

    private String sellable(String price) {
        String courseId = id("course");
        courses.save(SellableCourse.builder().courseId(courseId).title("IT course").price(new BigDecimal(price))
                .instructorId(id("instructor")).sellable(true).updatedAt(LocalDateTime.now()).build());
        return courseId;
    }

    private void setSellable(String courseId, boolean sellable) {
        SellableCourse course = courses.findById(courseId).orElseThrow();
        course.setSellable(sellable);
        courses.save(course);
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
