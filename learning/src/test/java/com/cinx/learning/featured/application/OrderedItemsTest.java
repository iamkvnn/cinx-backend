package com.cinx.learning.featured.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.NotFoundException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderedItemsTest {
    private final List<String> store = new ArrayList<>(List.of("a", "b", "c"));
    private final Map<String, Integer> order = new HashMap<>();
    private final List<String> savedOrder = new ArrayList<>();
    private final OrderedItems<String> items = new OrderedItems<>("Path",
            id -> store.stream().filter(id::equals).findFirst(), store::remove, () -> new ArrayList<>(store),
            savedOrder::addAll, item -> item, order::put);

    @Test
    void removeDeletesTheItemAndNamesAMissingOne() {
        items.remove("b");

        assertThat(store).containsExactly("a", "c");
        assertThatThrownBy(() -> items.require("zz")).isInstanceOf(NotFoundException.class)
                .hasMessage("Path not found with id: zz");
    }

    @Test
    void reorderNumbersAndSavesTheItemsInTheNewOrder() {
        items.reorder(List.of("c", "a", "b"));

        assertThat(order).containsEntry("c", 0).containsEntry("a", 1).containsEntry("b", 2);
        assertThat(savedOrder).containsExactly("c", "a", "b");
    }

    @Test
    void reorderMustNameEveryItemExactlyOnce() {
        for (List<String> ids : List.of(List.of("a", "b"), List.of("a", "b", "b"), List.of("a", "b", "x"))) {
            assertThatThrownBy(() -> items.reorder(ids)).isInstanceOf(BadRequestException.class);
        }
        assertThat(savedOrder).isEmpty();
        assertThat(order).isEmpty();
    }
}
