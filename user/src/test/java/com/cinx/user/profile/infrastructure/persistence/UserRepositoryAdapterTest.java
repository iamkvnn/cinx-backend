package com.cinx.user.profile.infrastructure.persistence;

import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.user.profile.application.query.UserView;
import com.cinx.user.profile.domain.InstructorApplicationStatus;
import com.cinx.user.profile.domain.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserRepositoryAdapterTest {
    @Mock UserJpaRepository jpa;
    @Spy UserPersistenceMapper mapper = new UserPersistenceMapperImpl();
    @InjectMocks UserRepositoryAdapter adapter;

    private UserJpaEntity row(String id, String userId) {
        UserJpaEntity e = UserJpaEntity.builder().userId(userId).email(userId + "@x.io").name("N-" + userId).build();
        e.setId(id);
        e.setVersion(1L);
        return e;
    }

    @Test
    void finderMethodsMapRowsToDomain() {
        when(jpa.findByUserId("u1")).thenReturn(Optional.of(row("r1", "u1")));
        when(jpa.findByEmail("none@x.io")).thenReturn(Optional.empty());
        when(jpa.findAllByEmailIgnoreCase("A@x.io")).thenReturn(List.of(row("r1", "u1"), row("r2", "u2")));
        when(jpa.findAllByUserIdIn(List.of("u2"))).thenReturn(List.of(row("r2", "u2")));
        when(jpa.existsByEmail("u1@x.io")).thenReturn(true);

        assertThat(adapter.findByUserId("u1")).get().extracting(User::getName).isEqualTo("N-u1");
        assertThat(adapter.findByEmail("none@x.io")).isEmpty();
        assertThat(adapter.findAllByEmailIgnoreCase("A@x.io")).extracting(User::getUserId).containsExactly("u1", "u2");
        assertThat(adapter.findAllByUserIdIn(List.of("u2"))).extracting(User::getUserId).containsExactly("u2");
        assertThat(adapter.existsByEmail("u1@x.io")).isTrue();
    }

    @Test
    void aNewProfileIsInsertedAsANewRow() {
        when(jpa.save(any(UserJpaEntity.class))).thenAnswer(i -> {
            UserJpaEntity e = i.getArgument(0);
            e.setId("generated");
            return e;
        });

        User saved = adapter.save(User.builder().userId("u1").email("a@x.io").name("Ann").build());

        assertThat(saved.getId()).isEqualTo("generated");
        verify(jpa, never()).findById(any());
    }

    @Test
    void anExistingProfileIsWrittenOntoItsStoredRowKeepingItsLockVersion() {
        UserJpaEntity stored = row("r1", "u1");
        stored.setVersion(5L);
        when(jpa.findById("r1")).thenReturn(Optional.of(stored));
        when(jpa.save(stored)).thenReturn(stored);

        User saved = adapter.save(User.builder().id("r1").userId("u1").email("u1@x.io").name("Renamed").build());

        assertThat(stored.getName()).isEqualTo("Renamed");
        assertThat(saved.getVersion()).isEqualTo(5L);
    }

    @Test
    void savingAProfileWhoseRowIsGoneFailsLoudly() {
        when(jpa.findById("r9")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> adapter.save(User.builder().id("r9").userId("u9").build()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("r9");
        verify(jpa, never()).save(any());
    }

    @Test
    void queriesAdapterPagesFromOneBasedPageAndAppliesTheSort() {
        UserQueriesAdapter queries = new UserQueriesAdapter(jpa, mapper);
        when(jpa.findAll(any(), any(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(row("r1", "u1")), org.springframework.data.domain.PageRequest.of(1, 5), 11));

        PageResult<UserView> result = queries.findAll("ann", true, InstructorApplicationStatus.PENDING,
                new PageQuery(2, 5, "{\"name\":\"DESC\"}"));

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(jpa).findAll(org.mockito.ArgumentMatchers.eq("ann"), org.mockito.ArgumentMatchers.eq(true),
                org.mockito.ArgumentMatchers.eq(InstructorApplicationStatus.PENDING), pageable.capture());
        assertThat(pageable.getValue().getPageNumber()).isEqualTo(1);
        assertThat(pageable.getValue().getPageSize()).isEqualTo(5);
        assertThat(pageable.getValue().getSort().getOrderFor("name").getDirection()).isEqualTo(Sort.Direction.DESC);
        assertThat(result.totalElements()).isEqualTo(11);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.content()).extracting(UserView::userId).containsExactly("u1");
    }

    @Test
    void queriesAdapterDelegatesTheCounts() {
        UserQueriesAdapter queries = new UserQueriesAdapter(jpa, mapper);
        LocalDateTime a = LocalDateTime.of(2026, 1, 1, 0, 0);
        LocalDateTime b = a.plusDays(1);
        when(jpa.countTotalUsers()).thenReturn(42L);
        when(jpa.countUsersBetween(a, b)).thenReturn(3L);

        assertThat(queries.countTotalUsers()).isEqualTo(42);
        assertThat(queries.countUsersBetween(a, b)).isEqualTo(3);
    }
}
