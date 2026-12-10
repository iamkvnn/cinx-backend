package com.cinx.auth.oauth.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class JdbcServiceClientRepositoryTest {
    @Test
    @SuppressWarnings("unchecked")
    void oneClientIsReadByItsIdNotByScanningEveryClient() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), eq("cinx-campus-service"))).thenReturn(List.of());

        assertThat(new JdbcServiceClientRepository(jdbc).find("cinx-campus-service")).isEmpty();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), eq("cinx-campus-service"));
        assertThat(sql.getValue()).contains("from service_client where client_id = ?");
    }
}
