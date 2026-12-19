package com.cinx.common.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FeatureQuotaTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void readsTheLimit() throws Exception {
        assertThat(FeatureQuota.limitOf(mapper.readTree("{\"limit\":3000}"))).isEqualTo(3000L);
    }

    @Test
    void prefersQuotaLimitOverLimit() throws Exception {
        assertThat(FeatureQuota.limitOf(mapper.readTree("{\"quotaLimit\":5,\"limit\":3000}"))).isEqualTo(5L);
    }

    @Test
    void returnsNullForAFeatureWithoutALimit() throws Exception {
        assertThat(FeatureQuota.limitOf(mapper.readTree("{\"enabled\":true}"))).isNull();
        assertThat(FeatureQuota.limitOf(mapper.readTree("{\"enabled\":true,\"limit\":null}"))).isNull();
    }
}
