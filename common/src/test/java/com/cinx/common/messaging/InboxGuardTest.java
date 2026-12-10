package com.cinx.common.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InboxGuardTest {

    @Test
    void claimSucceedsWhenTheRowIsInserted() {
        assertThat(InboxGuard.claim(() -> { })).isTrue();
    }

    @Test
    void claimReportsADuplicateKeyInsteadOfThrowing() {
        boolean claimed = InboxGuard.claim(() -> {
            throw new DataIntegrityViolationException("duplicate");
        });

        assertThat(claimed).isFalse();
    }

    @Test
    void claimLetsOtherFailuresThrough() {
        assertThatThrownBy(() -> InboxGuard.claim(() -> {
            throw new IllegalStateException("db down");
        })).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void runOnceSkipsAProcessedMessage() throws Exception {
        List<String> marked = new ArrayList<>();
        boolean[] ran = {false};

        boolean result = InboxGuard.runOnce("m1", Set.of("m1")::contains, marked::add, () -> {
            ran[0] = true;
            return true;
        });

        assertThat(result).isFalse();
        assertThat(ran[0]).isFalse();
        assertThat(marked).isEmpty();
    }

    @Test
    void runOnceMarksAfterTheHandlerSaysProcessed() throws Exception {
        List<String> marked = new ArrayList<>();

        boolean result = InboxGuard.runOnce("m1", id -> false, marked::add, () -> true);

        assertThat(result).isTrue();
        assertThat(marked).containsExactly("m1");
    }

    @Test
    void runOnceDoesNotMarkAnIgnoredMessage() throws Exception {
        List<String> marked = new ArrayList<>();

        boolean result = InboxGuard.runOnce("m1", id -> false, marked::add, () -> false);

        assertThat(result).isTrue();
        assertThat(marked).isEmpty();
    }

    @Test
    void runOnceMarksNothingWhenTheHandlerFails() {
        List<String> marked = new ArrayList<>();

        assertThatThrownBy(() -> InboxGuard.runOnce("m1", id -> false, marked::add, () -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(marked).isEmpty();
    }
}
