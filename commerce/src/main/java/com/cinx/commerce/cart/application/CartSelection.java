package com.cinx.commerce.cart.application;

import com.cinx.common.exception.BadRequestException;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Which cart courses a checkout or a voucher preview is about: the courses asked for, or the whole cart when none are named. */
public final class CartSelection {
    private CartSelection() {
    }

    /**
     * @param cartCourseIds the learner's cart, in cart order
     * @param requested the course ids asked for; null or empty means the whole cart
     * @return the asked courses in cart order
     * @throws BadRequestException when the cart is empty or an asked course is not in it
     */
    public static List<String> within(List<String> cartCourseIds, Collection<String> requested) {
        if (cartCourseIds.isEmpty()) throw new BadRequestException("Cart is empty");
        Set<String> asked = distinct(requested);
        if (asked.isEmpty()) return cartCourseIds;
        if (!cartCourseIds.containsAll(asked)) throw new BadRequestException("A selected course is not in the cart");
        return cartCourseIds.stream().filter(asked::contains).toList();
    }

    /** The asked ids without blanks and repeats, in a stable order; empty when nothing was asked. */
    public static Set<String> distinct(Collection<String> requested) {
        Set<String> asked = new LinkedHashSet<>();
        if (requested != null) requested.stream().filter(id -> id != null && !id.isBlank()).map(String::trim).forEach(asked::add);
        return asked;
    }
}
