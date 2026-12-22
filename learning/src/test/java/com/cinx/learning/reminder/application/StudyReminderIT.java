package com.cinx.learning.reminder.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.cinx.common.exception.BadRequestException;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.reminder.domain.ReminderAuthor;
import com.cinx.learning.reminder.domain.ReminderReason;
import com.cinx.learning.reminder.domain.StudyReminderLog;
import com.cinx.learning.reminder.domain.StudyReminderLogRepository;
import com.cinx.learning.reminder.domain.StudyReminderPreference;
import com.cinx.learning.reminder.domain.StudyReminderPreferenceRepository;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

/**
 * Study reminder preference and the one-per-day log over real MySQL: the 8–20 hour window and 19:00 default, one
 * reminder per learner and day, and the week count the cap reads. The notification outbox is mocked.
 */
@Transactional
class StudyReminderIT extends AbstractMySqlContainerTest {

    @Autowired StudyReminderPreferenceService preferences;
    @Autowired StudyReminderPreferenceRepository preferenceRepository;
    @Autowired StudyReminderLogRepository logs;
    @Autowired StudyReminderSender sender;
    @Autowired EntityManager em;

    @Test
    @Tag("TC-NOTI-04-01")
    void aLearnerWithNoStoredPreferenceGetsTheDefaultOfSevenInTheEvening() {
        StudyReminderPreference preference = preferences.get(id("learner"));

        assertThat(preference.isEnabled()).isTrue();
        assertThat(preference.getHour()).isEqualTo(19);
    }

    @Test
    @Tag("TC-NOTI-04-01")
    void theFirstAndLastAllowedHoursAreAcceptedAndTheHoursJustOutsideAreRefused() {
        String user = id("learner");

        assertThat(preferences.update(user, true, 8).getHour()).isEqualTo(8);
        assertThat(preferences.update(user, true, 20).getHour()).isEqualTo(20);
        assertThatThrownBy(() -> preferences.update(user, true, 7)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> preferences.update(user, true, 21)).isInstanceOf(BadRequestException.class);
        em.flush();
        em.clear();

        assertThat(preferences.get(user).getHour()).isEqualTo(20);
    }

    @Test
    @Tag("TC-NOTI-04-01")
    void updatingTwiceKeepsOneRowAndTurningItOffIsStored() {
        String user = id("learner");
        preferences.update(user, true, 9);
        em.flush();
        em.clear();

        preferences.update(user, false, 12);
        em.flush();
        em.clear();

        StudyReminderPreference stored = preferenceRepository.findByUserId(user).orElseThrow();
        assertThat(stored.isEnabled()).isFalse();
        assertThat(stored.getHour()).isEqualTo(12);
        assertThat(preferenceRepository.findByUserIds(List.of(user))).hasSize(1);
    }

    @Test
    @Tag("TC-NOTI-04-01")
    void onePersonsPreferenceDoesNotChangeAnothers() {
        String early = id("early");
        String other = id("other");
        preferences.update(early, false, 8);
        em.flush();
        em.clear();

        assertThat(preferences.get(other).isEnabled()).isTrue();
        assertThat(preferences.get(other).getHour()).isEqualTo(19);
    }

    @Test
    @Tag("TC-NOTI-04-03")
    void aSecondReminderForTheSameLearnerAndDayIsRefusedByTheDatabase() {
        String user = id("learner");
        LocalDate day = LocalDate.of(2026, 12, 21);
        logs.insert(log(user, day));

        assertThatThrownBy(() -> {
            logs.insert(log(user, day));
            em.flush();
        }).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Tag("TC-NOTI-04-03")
    void theSenderRollsBackNoEventWhenTheLogRowIsADuplicate() {
        String user = id("learner");
        LocalDate day = LocalDate.of(2026, 12, 21);
        logs.insert(log(user, day));
        em.flush();

        assertThatThrownBy(() -> {
            sender.send(user, day, ReminderTemplates.reviewsDue(3), ReminderAuthor.TEMPLATE);
            em.flush();
        }).isInstanceOf(DataIntegrityViolationException.class);

        verify(notifications, never()).publishStudyReminderDue(any());
    }

    @Test
    @Tag("TC-NOTI-04-02")
    void aSentReminderIsLoggedWithItsReasonAndPublishedOnce() {
        String user = id("learner");
        LocalDate day = LocalDate.of(2026, 12, 22);

        sender.send(user, day, ReminderTemplates.reviewsDue(25), ReminderAuthor.TEMPLATE);
        em.flush();
        em.clear();

        assertThat(logs.existsByUserIdAndReminderDate(user, day)).isTrue();
        assertThat(logs.existsByUserIdAndReminderDate(user, day.minusDays(1))).isFalse();
        verify(notifications).publishStudyReminderDue(any());
    }

    @Test
    @Tag("TC-NOTI-04-03")
    void theWeekCountIncludesBothEndDaysAndIgnoresOtherLearners() {
        String busy = id("busy");
        String quiet = id("quiet");
        LocalDate today = LocalDate.of(2026, 12, 22);
        for (int back = 1; back <= 6; back++) {
            logs.insert(log(busy, today.minusDays(back)));
        }
        logs.insert(log(busy, today.minusDays(7)));
        logs.insert(log(quiet, today));
        em.flush();
        em.clear();

        Map<String, Long> counts = logs.countsByUserIdBetween(List.of(busy, quiet), today.minusDays(6), today.minusDays(1));

        assertThat(counts).containsEntry(busy, 6L).doesNotContainKey(quiet);
        assertThat(logs.countByUserIdAndReminderDateBetween(busy, today.minusDays(7), today.minusDays(1))).isEqualTo(7);
        assertThat(logs.userIdsRemindedOn(List.of(busy, quiet), today)).isEqualTo(Set.of(quiet));
    }

    @Test
    @Tag("TC-NOTI-04-03")
    void anEmptyCandidateListReadsAsNobodyReminded() {
        LocalDate today = LocalDate.of(2026, 12, 22);

        assertThat(logs.userIdsRemindedOn(List.of(), today)).isEmpty();
        assertThat(logs.countsByUserIdBetween(List.of(), today.minusDays(6), today)).isEmpty();
    }

    private static StudyReminderLog log(String user, LocalDate day) {
        return StudyReminderLog.builder().id(UUID.randomUUID().toString()).userId(user).reminderDate(day)
                .reason(ReminderReason.INACTIVE).writtenBy(ReminderAuthor.TEMPLATE).createdAt(Instant.now()).build();
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
