package com.cinx.common.paging;

import com.cinx.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PageQueryTest {
    @Test
    void aPageBelowOneIsRefused() {
        assertThatThrownBy(() -> new PageQuery(0, 10, null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> new PageQuery(-1, 10, null)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void askingForEveryRowNeedsNoPageNumber() {
        assertThat(PageQuery.unpaged().isUnpaged()).isTrue();
        assertThat(PageQuery.first(5).page()).isEqualTo(1);
    }
}
