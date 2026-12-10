package com.cinx.learning.featured.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** The lookup, removal and reorder steps the featured paths, courses and reviews share; callers hold the transaction. */
final class OrderedItems<T> {
    private final String label;
    private final Function<String, Optional<T>> find;
    private final Consumer<T> delete;
    private final Supplier<List<T>> all;
    private final Consumer<List<T>> saveAll;
    private final Function<T, String> id;
    private final BiConsumer<T, Integer> setOrder;

    OrderedItems(String label, Function<String, Optional<T>> find, Consumer<T> delete, Supplier<List<T>> all,
                 Consumer<List<T>> saveAll, Function<T, String> id, BiConsumer<T, Integer> setOrder) {
        this.label = label;
        this.find = find;
        this.delete = delete;
        this.all = all;
        this.saveAll = saveAll;
        this.id = id;
        this.setOrder = setOrder;
    }

    T require(String itemId) {
        return find.apply(itemId).orElseThrow(() -> new NotFoundException(label + " not found with id: " + itemId));
    }

    void remove(String itemId) {
        delete.accept(require(itemId));
    }

    /** Reorder must name every existing item exactly once, so no item is silently dropped from the order. */
    void reorder(List<String> orderedIds) {
        List<T> items = all.get();
        Set<String> existing = items.stream().map(id).collect(Collectors.toSet());
        if (orderedIds.size() != existing.size() || !existing.equals(new HashSet<>(orderedIds))) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "Reorder must list every item exactly once");
        }
        Map<String, T> byId = items.stream().collect(Collectors.toMap(id, Function.identity()));
        for (int i = 0; i < orderedIds.size(); i++) {
            setOrder.accept(byId.get(orderedIds.get(i)), i);
        }
        items.sort(Comparator.comparing(item -> orderedIds.indexOf(id.apply(item))));
        saveAll.accept(items);
    }
}
