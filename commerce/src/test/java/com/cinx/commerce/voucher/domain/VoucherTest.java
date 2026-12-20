package com.cinx.commerce.voucher.domain;

import org.junit.jupiter.api.Test;


import static org.assertj.core.api.Assertions.assertThat;

class VoucherTest {
    @Test
    void eachUseCountsOnce() {
        Voucher voucher = Voucher.builder().id("v1").usedCount(4).build();

        voucher.recordUse();

        assertThat(voucher.getUsedCount()).isEqualTo(5);
    }
}
