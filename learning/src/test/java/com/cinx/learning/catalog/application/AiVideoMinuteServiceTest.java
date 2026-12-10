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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class AiVideoMinuteServiceTest {
    // 2026-11-24 09:00 UTC: the period is November 2026
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-24T09:00:00Z"), ZoneOffset.UTC);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 24, 9, 0);
    private static final String MINUTES = "learning.instructor.ai-video.minutes";
    private static final String CAP = "learning.instructor.ai-video.max-minutes";
    private static final String SLIDES = "learning.instructor.ai-slides";

    @Mock
    private AiVideoMinuteLedger ledger;
    @Mock
    private SubscriptionFeatureAccess features;
    @Mock
    private CatalogLookup catalogLookup;

    private AiVideoMinuteService service;

    @BeforeEach
    void setUp() {
        service = new AiVideoMinuteService(ledger, features, catalogLookup, CLOCK);
        lenient().doReturn(Optional.of(CourseInfo.builder().id("c1").instructorId("owner-1").build())).when(catalogLookup).course("c1");
    }

    private void plan(long minutes, long cap) {
        lenient().doReturn(Optional.of(minutes)).when(features).allowance("owner-1", MINUTES, NOW);
        lenient().doReturn(Optional.of(cap)).when(features).allowance("owner-1", CAP, NOW);
        lenient().doReturn(true).when(ledger).reserve(anyString(), anyString(), anyString(), anyLong(), anyLong(), any());
    }

    @Test
    void theOwnersPlanPaysWhoeverPressedExport() {
        plan(60, 15);

        assertThat(service.hold("c1", "b1", 3)).isNull();

        verify(ledger).reserve("owner-1", "CM:2026-11", "b1", 3, 60, NOW);
    }

    @Test
    void aPlanWithoutAiVideoMinutesHoldsNothing() {
        doReturn(Optional.empty()).when(features).allowance("owner-1", MINUTES, NOW);

        assertThat(service.hold("c1", "b1", 3)).isEqualTo(AiVideoMinuteService.Refusal.NOT_IN_PLAN);
        verifyNoInteractions(ledger);
    }

    @Test
    void aPlanGrantingZeroMinutesIsNotInThePlan() {
        plan(0, 15);

        assertThat(service.hold("c1", "b1", 1)).isEqualTo(AiVideoMinuteService.Refusal.NOT_IN_PLAN);
        verifyNoInteractions(ledger);
    }

    @Test
    void aCourseWithNoOwnerHoldsNothing() {
        doReturn(Optional.empty()).when(catalogLookup).course("c2");

        assertThat(service.hold("c2", "b1", 3)).isEqualTo(AiVideoMinuteService.Refusal.NOT_IN_PLAN);
        verifyNoInteractions(ledger, features);
    }

    @Test
    void aVideoLongerThanThePlansCapIsRefusedBeforeAnyMinuteIsHeld() {
        plan(60, 10);

        assertThat(service.hold("c1", "b1", 11)).isEqualTo(AiVideoMinuteService.Refusal.OVER_CAP);
        verifyNoInteractions(ledger);
    }

    @Test
    void aVideoExactlyAtTheCapIsAllowed() {
        plan(60, 10);

        assertThat(service.hold("c1", "b1", 10)).isNull();
    }

    @Test
    void aPlanWithoutACapRefusesEveryVideo() {
        plan(60, 0);

        assertThat(service.hold("c1", "b1", 1)).isEqualTo(AiVideoMinuteService.Refusal.OVER_CAP);
    }

    @Test
    void anUnlimitedCapAllowsAnyLength() {
        plan(60, Long.MAX_VALUE);

        assertThat(service.hold("c1", "b1", 500)).isNull();
    }

    @Test
    void notEnoughMinutesLeftIsRefused() {
        plan(60, 15);
        doReturn(false).when(ledger).reserve("owner-1", "CM:2026-11", "b1", 5, 60, NOW);

        assertThat(service.hold("c1", "b1", 5)).isEqualTo(AiVideoMinuteService.Refusal.NO_MINUTES);
    }

    @Test
    void settleChargesTheMeasuredLengthRoundedUp() {
        service.settle("b1", 5, 130);

        verify(ledger).settle("b1", 3L, NOW);
    }

    @Test
    void settleNeverChargesMoreThanWasHeld() {
        service.settle("b1", 2, 600);

        verify(ledger).settle("b1", 2L, NOW);
    }

    @Test
    void settleWithNoMeasuredLengthChargesWhatWasHeld() {
        service.settle("b1", 4, null);

        verify(ledger).settle(eq("b1"), eq(null), eq(NOW));
    }

    @Test
    void releaseChargesNothing() {
        service.release("b1");

        verify(ledger).release("b1", NOW);
    }

    @Test
    void aCancellationChargesTheRenderedPartAndCapsItAtTheHold() {
        service.chargeRendered("b1", 5, 61);
        service.chargeRendered("b2", 2, 900);
        service.chargeRendered("b3", 5, 0);
        service.chargeRendered("b4", 5, null);

        verify(ledger).settle("b1", 2L, NOW);
        verify(ledger).settle("b2", 2L, NOW);
        verify(ledger).settle("b3", 0L, NOW);
        verify(ledger).settle("b4", 0L, NOW);
    }

    @Test
    void allowanceShowsWhatIsLeftAndWhenItIsGivenAgain() {
        plan(60, 15);
        doReturn(25L).when(ledger).committed("owner-1", "CM:2026-11");
        doReturn(true).when(features).hasFeature("owner-1", SLIDES, NOW);

        AiVideoMinuteService.Allowance allowance = service.allowance("c1");

        assertThat(allowance.slidesAllowed()).isTrue();
        assertThat(allowance.videoAllowed()).isTrue();
        assertThat(allowance.videoMinutesLeft()).isEqualTo(35);
        assertThat(allowance.videoMinutesTotal()).isEqualTo(60);
        assertThat(allowance.maxVideoMinutes()).isEqualTo(15);
        assertThat(allowance.resetsAt()).isEqualTo(Instant.parse("2026-12-01T00:00:00Z"));
    }

    @Test
    void aPlanWithoutAiVideoShowsNoVideoAndNoMinutes() {
        doReturn(Optional.empty()).when(features).allowance("owner-1", MINUTES, NOW);
        doReturn(Optional.empty()).when(features).allowance("owner-1", CAP, NOW);
        doReturn(false).when(features).hasFeature("owner-1", SLIDES, NOW);

        AiVideoMinuteService.Allowance allowance = service.allowance("c1");

        assertThat(allowance.videoAllowed()).isFalse();
        assertThat(allowance.slidesAllowed()).isFalse();
        assertThat(allowance.videoMinutesLeft()).isZero();
        assertThat(allowance.videoMinutesTotal()).isZero();
    }
}
