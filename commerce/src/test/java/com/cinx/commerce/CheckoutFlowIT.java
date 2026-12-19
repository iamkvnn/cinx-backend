package com.cinx.commerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cinx.commerce.cart.application.CartService;
import com.cinx.commerce.catalog.domain.SellableCourse;
import com.cinx.commerce.catalog.domain.SellableCourseRepository;
import com.cinx.commerce.order.application.OrderService;
import com.cinx.commerce.order.application.command.CheckoutCommand;
import com.cinx.commerce.order.domain.OrderStatus;
import com.cinx.commerce.shared.domain.DiscountType;
import com.cinx.commerce.voucher.application.VoucherService;
import com.cinx.commerce.voucher.application.command.CreateVoucherCommand;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.NotFoundException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Cart, voucher, idempotent checkout and cancel over a real MySQL (F-02, NFR-15). */
class CheckoutFlowIT extends AbstractMySqlContainerTest {
    @Autowired CartService cart;
    @Autowired OrderService orders;
    @Autowired VoucherService vouchers;
    @Autowired SellableCourseRepository courses;
    @Autowired JdbcTemplate jdbc;

    @Test
    void repeatedCheckoutWithTheSameKeyReturnsTheSameOrderOnly() {
        String user = id("user");
        String course = sellable("500000");
        cart.add(user, course);
        String key = id("key");

        var first = orders.checkout(user, key, new CheckoutCommand(null, null));
        var again = orders.checkout(user, key, new CheckoutCommand(null, null));

        assertThat(again.id()).isEqualTo(first.id());
        assertThat(first.status()).isEqualTo(OrderStatus.PENDING);
        assertThat(first.totalAmount()).isEqualByComparingTo("500000");
        assertThat(jdbc.queryForObject("select count(*) from commerce_order where user_id = ?", Integer.class, user)).isEqualTo(1);
        assertThat(cart.findAll(user)).isEmpty();
    }

    @Test
    void sameKeyWithAnotherVoucherIsRefused() {
        String user = id("user");
        cart.add(user, sellable("500000"));
        String key = id("key");
        orders.checkout(user, key, new CheckoutCommand(null, null));

        assertThatThrownBy(() -> orders.checkout(user, key, new CheckoutCommand("OTHER", null)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void percentVoucherLowersTheTotalAndTheDiscountIsSnapshotted() {
        String user = id("user");
        cart.add(user, sellable("400000"));
        String code = "IT" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        var now = LocalDateTime.now();
        vouchers.create(new CreateVoucherCommand(code, DiscountType.PERCENT, new BigDecimal("25"), new BigDecimal("500000"), BigDecimal.ZERO, 0,
                100, 1, false, now.minusDays(1), now.plusDays(30), Set.of()));

        var order = orders.checkout(user, id("key"), new CheckoutCommand(code, null));

        assertThat(order.discountAmount()).isEqualByComparingTo("100000");
        assertThat(order.totalAmount()).isEqualByComparingTo("300000");
        assertThat(order.voucher().code()).isEqualTo(code);
    }

    @Test
    void emptyCartCannotCheckOut() {
        assertThatThrownBy(() -> orders.checkout(id("user"), id("key"), new CheckoutCommand(null, null)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void pendingOrderCanBeCancelledOnlyByItsOwner() {
        String user = id("user");
        cart.add(user, sellable("100000"));
        var order = orders.checkout(user, id("key"), new CheckoutCommand(null, null));

        assertThatThrownBy(() -> orders.findById(id("other"), order.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> orders.cancel(id("other"), order.id())).isInstanceOf(NotFoundException.class);
        assertThat(orders.cancel(user, order.id()).status()).isEqualTo(OrderStatus.CANCELLED);
        assertThatThrownBy(() -> orders.cancel(user, order.id())).isInstanceOf(BadRequestException.class);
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
}
