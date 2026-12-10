package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class SubtitleMinuteServiceTest {
    // 2026-10-13 09:00 UTC: the period is October 2026
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-13T09:00:00Z"), ZoneOffset.UTC);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 13, 9, 0);
    private static final String MINUTES = "learning.instructor.subtitle.minutes";
    private static final String LONGEST = "learning.instructor.subtitle.max-video-minutes";

    @Mock
    private SubtitleMinuteLedger ledger;
    @Mock
    private SubscriptionFeatureAccess features;
    @Mock
    private CatalogLookup catalogLookup;

    private SubtitleMinuteService service;

    @BeforeEach
    void setUp() {
        service = new SubtitleMinuteService(ledger, features, catalogLookup, CLOCK);
        lenient().doReturn(Optional.of(CourseInfo.builder().id("c1").instructorId("owner-1").build())).when(catalogLookup).course("c1");
    }

    private void plan(long minutes, long longest) {
        lenient().doReturn(Optional.of(minutes)).when(features).allowance("owner-1", MINUTES, NOW);
        lenient().doReturn(Optional.of(longest)).when(features).allowance("owner-1", LONGEST, NOW);
        lenient().doReturn(true).when(ledger).reserve(anyString(), anyString(), anyString(), anyLong(), anyLong(), any());
    }

    @Test
    void aPlanWithoutSubtitleMinutesHoldsNothing() {
        doReturn(Optional.empty()).when(features).allowance("owner-1", MINUTES, NOW);

        assertThat(service.hold("c1", "job-1", 600, true)).isEqualTo(SubtitleMinuteService.Refusal.NOT_IN_PLAN);
        verifyNoInteractions(ledger);
    }

    @Test
    void aPlanGrantingZeroMinutesHoldsNothing() {
        plan(0, 15);

        assertThat(service.hold("c1", "job-1", 600, false)).isEqualTo(SubtitleMinuteService.Refusal.NOT_IN_PLAN);
        verifyNoInteractions(ledger);
    }

    @Test
    void aCourseWithNoOwnerHoldsNothing() {
        doReturn(Optional.empty()).when(catalogLookup).course("c2");

        assertThat(service.hold("c2", "job-1", 600, true)).isEqualTo(SubtitleMinuteService.Refusal.NOT_IN_PLAN);
        verifyNoInteractions(ledger, features);
    }

    @Test
    void anAutomaticJobTakesAVideoOfExactlyThePlansLongest() {
        plan(50, 15);

        // 900 s = 15 min, not more than the 15 allowed
        assertThat(service.hold("c1", "job-1", 900, true)).isNull();
        verify(ledger).reserve("owner-1", "CM:2026-10", "job-1", 15, 50, NOW);
    }

    @Test
    void anAutomaticJobRefusesAVideoOneSecondPastThePlansLongest() {
        plan(50, 15);

        // 901 s rounds up to 16 min, past the 15 allowed
        assertThat(service.hold("c1", "job-1", 901, true)).isEqualTo(SubtitleMinuteService.Refusal.VIDEO_TOO_LONG);
        verify(ledger, never()).reserve(anyString(), anyString(), anyString(), anyLong(), anyLong(), any());
    }

    @Test
    void aManualJobIsNotBoundByTheLongestVideo() {
        plan(500, 15);

        // 3600 s = 60 min; the longest-video limit is for automatic jobs only
        assertThat(service.hold("c1", "job-1", 3600, false)).isNull();
        verify(ledger).reserve("owner-1", "CM:2026-10", "job-1", 60, 500, NOW);
    }

    @Test
    void aPartMinuteIsHeldAsAWholeOne() {
        plan(50, 15);

        // 61 s = 1 min 1 s, held as 2 min
        service.hold("c1", "job-1", 61, true);
        verify(ledger).reserve("owner-1", "CM:2026-10", "job-1", 2, 50, NOW);
    }

    @Test
    void anAutomaticJobNeedsAKnownLength() {
        plan(50, 15);

        assertThat(service.hold("c1", "job-1", null, true)).isEqualTo(SubtitleMinuteService.Refusal.UNKNOWN_LENGTH);
        verify(ledger, never()).reserve(anyString(), anyString(), anyString(), anyLong(), anyLong(), any());
    }

    @Test
    void aManualJobOfUnknownLengthHoldsThePlansLongestVideo() {
        plan(50, 15);

        assertThat(service.hold("c1", "job-1", null, false)).isNull();
        verify(ledger).reserve("owner-1", "CM:2026-10", "job-1", 15, 50, NOW);
    }

    @Test
    void aSpentPoolIsSaidSo() {
        plan(50, 15);
        doReturn(false).when(ledger).reserve(anyString(), anyString(), anyString(), anyLong(), anyLong(), any());

        assertThat(service.hold("c1", "job-1", 600, true)).isEqualTo(SubtitleMinuteService.Refusal.NO_MINUTES);
    }

    @Test
    void anUnlimitedLongestTakesAnyLength() {
        plan(Long.MAX_VALUE, Long.MAX_VALUE);

        // 4 h = 240 min
        assertThat(service.hold("c1", "job-1", 4 * 3600, true)).isNull();
        verify(ledger).reserve("owner-1", "CM:2026-10", "job-1", 240, Long.MAX_VALUE, NOW);
    }

    @Test
    void aFinishedJobIsChargedTheMeasuredLengthRoundedUp() {
        // 125.4 s = 2 min 5.4 s, charged 3 min
        service.settle("job-1", 125.4);
        verify(ledger).settle("job-1", 3L, NOW);
    }

    @Test
    void aFinishedJobWithoutAMeasureIsChargedWhatItHeld() {
        service.settle("job-1", null);
        verify(ledger).settle(eq("job-1"), eq(null), eq(NOW));
    }
}
