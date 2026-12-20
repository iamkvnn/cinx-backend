package com.cinx.learning.engagement.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CampusActivityServiceTest {
    @Mock
    private UserExperienceService experience;
    @Mock
    private IStreakService streaks;
    @InjectMocks
    private CampusActivityService service;

    @Test
    void aQuizGameEarnsABaseAndFivePerCorrectAnswerCappedAtTen() {
        assertThat(CampusActivityService.xpFor("QUIZ_GAME", 0, null)).isEqualTo(10);
        assertThat(CampusActivityService.xpFor("QUIZ_GAME", 3, null)).isEqualTo(25);
        assertThat(CampusActivityService.xpFor("QUIZ_GAME", 40, null)).isEqualTo(60);
        assertThat(CampusActivityService.xpFor("QUIZ_GAME", -2, null)).isEqualTo(10);
    }

    @Test
    void aLectureEarnsAMinuteEachFromFiveMinutesCappedAtThirty() {
        assertThat(CampusActivityService.xpFor("LECTURE", null, 4)).isZero();
        assertThat(CampusActivityService.xpFor("LECTURE", null, 12)).isEqualTo(12);
        assertThat(CampusActivityService.xpFor("LECTURE", null, 90)).isEqualTo(30);
        assertThat(CampusActivityService.xpFor("LECTURE", null, null)).isZero();
    }

    @Test
    void anUnknownActivityEarnsNothing() {
        assertThat(CampusActivityService.xpFor("DANCE", null, 25)).isZero();
        assertThat(CampusActivityService.xpFor(null, null, null)).isZero();
    }

    @Test
    @Tag("TC-CMP-06-01.2")
    void creditAwardsXpAndCountsTheDay() {
        assertThat(service.credit("u-1", "LECTURE", null, 15)).isEqualTo(15);

        verify(experience).award("u-1", 15);
        verify(streaks).updateStreakOnActivity("u-1");
    }

    @Test
    void anActivityWorthNothingTouchesNeitherXpNorStreak() {
        assertThat(service.credit("u-1", "LECTURE", null, 2)).isZero();

        verify(experience, never()).award(anyString(), anyInt());
        verify(streaks, never()).updateStreakOnActivity(anyString());
    }
}
