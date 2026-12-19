package com.cinx.commerce.cart.application;

import com.cinx.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CartSelectionTest {
    @Test
    void noCoursesNamedMeansTheWholeCart() {
        assertThat(CartSelection.within(List.of("c1", "c2"), null)).containsExactly("c1", "c2");
        assertThat(CartSelection.within(List.of("c1", "c2"), List.of())).containsExactly("c1", "c2");
        assertThat(CartSelection.within(List.of("c1", "c2"), Arrays.asList(" ", null))).containsExactly("c1", "c2");
    }

    @Test
    void theSelectionKeepsCartOrderAndDropsRepeats() {
        assertThat(CartSelection.within(List.of("c1", "c2", "c3"), List.of("c3", "c1", "c3"))).containsExactly("c1", "c3");
    }

    @Test
    void aCourseOutsideTheCartIsRefused() {
        assertThatThrownBy(() -> CartSelection.within(List.of("c1"), List.of("c1", "c9")))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("not in the cart");
    }

    @Test
    void anEmptyCartIsRefusedWhateverWasAsked() {
        assertThatThrownBy(() -> CartSelection.within(List.of(), null)).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Cart is empty");
        assertThatThrownBy(() -> CartSelection.within(List.of(), List.of("c1"))).isInstanceOf(BadRequestException.class);
    }
}
