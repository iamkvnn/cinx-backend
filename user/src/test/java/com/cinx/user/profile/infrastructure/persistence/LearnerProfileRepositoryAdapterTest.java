package com.cinx.user.profile.infrastructure.persistence;

import com.cinx.user.profile.domain.ContentLanguage;
import com.cinx.user.profile.domain.LearnerLevel;
import com.cinx.user.profile.domain.LearnerProfile;
import com.cinx.user.profile.domain.LearnerProfileStatus;
import com.cinx.user.profile.domain.LearningGoal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LearnerProfileRepositoryAdapterTest {
    @Mock LearnerProfileJpaRepository jpa;
    @InjectMocks LearnerProfileRepositoryAdapter adapter;
    private final LocalDateTime t = LocalDateTime.of(2026, 2, 3, 4, 5);

    private LearnerProfile profile(List<String> categories) {
        return LearnerProfile.builder().userId("u1").goal(LearningGoal.SKILL_UP).level(LearnerLevel.BASIC).minutesPerDay(30)
                .contentLanguage(ContentLanguage.EN).categoryIds(categories).personalizationConsent(true)
                .usageAnalyticsConsent(false).status(LearnerProfileStatus.COMPLETED).updatedAt(t).build();
    }

    @Test
    void anUnknownLearnerHasNoProfile() {
        when(jpa.findById("nobody")).thenReturn(Optional.empty());

        assertThat(adapter.findByUserId("nobody")).isEmpty();
    }

    @Test
    void aStoredRowComesBackWithItsTopicsAndConsents() {
        LearnerProfileJpaEntity row = new LearnerProfileJpaEntity();
        row.setUserId("u1");
        row.setStatus(LearnerProfileStatus.SKIPPED);
        row.setUpdatedAt(t);
        row.setCategoryIds(Set.of("c1"));
        row.setPersonalizationConsent(true);
        row.setUsageAnalyticsConsent(false);
        when(jpa.findById("u1")).thenReturn(Optional.of(row));

        LearnerProfile p = adapter.findByUserId("u1").orElseThrow();

        assertThat(p.getStatus()).isEqualTo(LearnerProfileStatus.SKIPPED);
        assertThat(p.getCategoryIds()).containsExactly("c1");
        assertThat(p.isPersonalizationConsent()).isTrue();
        assertThat(p.isUsageAnalyticsConsent()).isFalse();
    }

    @Test
    void aFirstSaveCreatesTheRowFromTheProfile() {
        when(jpa.findById("u1")).thenReturn(Optional.empty());
        when(jpa.save(any(LearnerProfileJpaEntity.class))).thenAnswer(i -> i.getArgument(0));

        LearnerProfile saved = adapter.save(profile(List.of("c1", "c2")));

        assertThat(saved.getGoal()).isEqualTo(LearningGoal.SKILL_UP);
        assertThat(saved.getMinutesPerDay()).isEqualTo(30);
        assertThat(saved.getCategoryIds()).containsExactlyInAnyOrder("c1", "c2");
        assertThat(saved.getUpdatedAt()).isEqualTo(t);
    }

    @Test
    void aLaterSaveEditsTheManagedTopicSetInPlaceDroppingRemovedTopics() {
        LearnerProfileJpaEntity row = new LearnerProfileJpaEntity();
        row.setUserId("u1");
        Set<String> managed = row.getCategoryIds();
        managed.addAll(List.of("old", "keep"));
        when(jpa.findById("u1")).thenReturn(Optional.of(row));
        when(jpa.save(row)).thenReturn(row);

        LearnerProfile saved = adapter.save(profile(List.of("keep", "new")));

        assertThat(row.getCategoryIds()).isSameAs(managed).containsExactlyInAnyOrder("keep", "new");
        assertThat(saved.getCategoryIds()).containsExactlyInAnyOrder("keep", "new");
    }
}
