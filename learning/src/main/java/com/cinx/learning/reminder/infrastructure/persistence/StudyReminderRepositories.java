package com.cinx.learning.reminder.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

interface StudyReminderPreferenceJpaRepository extends JpaRepository<StudyReminderPreferenceJpaEntity, String> {
}

interface StudyReminderLogJpaRepository extends JpaRepository<StudyReminderLogJpaEntity, String> {
    boolean existsByUserIdAndReminderDate(String userId, LocalDate reminderDate);

    long countByUserIdAndReminderDateBetween(String userId, LocalDate from, LocalDate to);

    @Query("select l.userId from StudyReminderLog l where l.userId in :userIds and l.reminderDate = :date")
    List<String> userIdsRemindedOn(@Param("userIds") Collection<String> userIds, @Param("date") LocalDate date);

    @Query("select l.userId, count(l) from StudyReminderLog l where l.userId in :userIds and l.reminderDate between :from and :to group by l.userId")
    List<Object[]> countsByUserIdBetween(@Param("userIds") Collection<String> userIds, @Param("from") LocalDate from, @Param("to") LocalDate to);
}
