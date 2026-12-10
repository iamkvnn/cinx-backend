package com.cinx.reporting.analytics.infrastructure.persistence;

import com.cinx.reporting.analytics.domain.ProductEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProductEventJdbcRepositoryTest {
    private static final LocalDateTime AT = LocalDateTime.parse("2026-11-30T10:00:00");

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ProductEventJdbcRepository repository = new ProductEventJdbcRepository(jdbc, new ObjectMapper());

    private static ProductEvent event(String id) {
        return new ProductEvent("u1", id, "page_view", AT, AT, Map.of("path", "/"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void insertsAllEventsInOneBatchAndCountsOnlyTheNewOnes() {
        List<ProductEvent> events = List.of(event("e1"), event("e2"), event("e3"));
        when(jdbc.batchUpdate(anyString(), eq(events), eq(3), any(ParameterizedPreparedStatementSetter.class)))
                .thenReturn(new int[][]{{1, 0, 1}});

        int inserted = repository.insertNew(events);

        assertThat(inserted).isEqualTo(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aBatchWithNoRowInfoCountsEveryEventAsInserted() {
        List<ProductEvent> events = List.of(event("e1"), event("e2"));
        when(jdbc.batchUpdate(anyString(), eq(events), anyInt(), any(ParameterizedPreparedStatementSetter.class)))
                .thenReturn(new int[][]{{Statement.SUCCESS_NO_INFO, Statement.SUCCESS_NO_INFO}});

        assertThat(repository.insertNew(events)).isEqualTo(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void bindsEachEventsColumnsInOrder() throws Exception {
        List<ProductEvent> events = List.of(event("e1"));
        when(jdbc.batchUpdate(anyString(), eq(events), anyInt(), any(ParameterizedPreparedStatementSetter.class)))
                .thenAnswer(call -> {
                    PreparedStatement ps = mock(PreparedStatement.class);
                    ((ParameterizedPreparedStatementSetter<ProductEvent>) call.getArgument(3)).setValues(ps, events.get(0));
                    verify(ps).setString(1, "u1");
                    verify(ps).setString(2, "e1");
                    verify(ps).setString(3, "page_view");
                    verify(ps).setString(6, "{\"path\":\"/\"}");
                    return new int[][]{{1}};
                });

        assertThat(repository.insertNew(events)).isEqualTo(1);
    }

    @Test
    void anEmptyListTouchesNoSql() {
        assertThat(repository.insertNew(List.of())).isZero();

        verify(jdbc, never()).batchUpdate(anyString(), any(List.class), anyInt(), any(ParameterizedPreparedStatementSetter.class));
    }
}
