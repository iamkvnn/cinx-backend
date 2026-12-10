package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ErrorCodedException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabSessionTicketView;
import com.cinx.learning.lab.application.query.LabSessionView;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabSession;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.progress.application.ProgressLookup;
import com.cinx.learning.shared.domain.LessonType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static com.cinx.learning.lab.application.LabEnvironmentFixtures.environmentLab;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LabSessionServiceTest {
    private static final String COURSE = "course-1";
    private static final String LESSON = "lesson-stable-7";
    private static final String OTHER_LESSON = "lesson-stable-8";
    private static final String SECRET = "unit-test-secret";
    private static final Instant START = Instant.parse("2026-11-15T08:00:00Z");

    private final ObjectMapper json = new ObjectMapper();
    private final LabFakes.Labs labs = new LabFakes.Labs();
    private final LabFakes.Releases releases = new LabFakes.Releases();
    private final LabFakes.Attempts attempts = new LabFakes.Attempts();
    private final LabEnvironmentFakes.Sessions sessions = new LabEnvironmentFakes.Sessions();
    private final LabEnvironmentFakes.Gate gate = new LabEnvironmentFakes.Gate();
    private final LabEnvironmentFakes.MinuteLedger ledger = new LabEnvironmentFakes.MinuteLedger();
    private final LabEnvironmentFakes.Events events = new LabEnvironmentFakes.Events();
    private final LabEnvironmentFakes.MutableClock clock = new LabEnvironmentFakes.MutableClock(START);
    private final SubscriptionFeatureAccess features = mock(SubscriptionFeatureAccess.class);
    private final ILessonService lessons = mock(ILessonService.class);
    private LabRelease published;
    private LabRelease otherPublished;
    private LabSessionService service;

    @BeforeEach
    void setUp() throws Exception {
        service = serviceWithCap(3);
        LabLesson lab = labs.save(environmentLab(LESSON, COURSE));
        published = publish(lab, "hash-1");
        LabLesson other = environmentLab(OTHER_LESSON, COURSE);
        other.setPreviewPorts(new java.util.ArrayList<>());
        otherPublished = publish(labs.save(other), "hash-2");
    }

    /** The fake ledger counts every learner together, so a test with many learners gives the plan room for all of them */
    private void roomForEveryone() {
        when(features.allowance(any(), eq(LabMinuteQuota.MINUTES), any())).thenReturn(Optional.of(10_000L));
    }

    private final LabEnvironmentFakes.Notifications notifications = new LabEnvironmentFakes.Notifications();

    private LabSessionService serviceWithCap(int cap) throws Exception {
        when(features.allowance(any(), eq(LabMinuteQuota.MINUTES), any())).thenReturn(Optional.of(120L));
        when(features.allowance(any(), eq(LabMinuteQuota.TEST_MINUTES), any())).thenReturn(Optional.of(120L));
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(true);
        LabMinuteQuota minutes = new LabMinuteQuota(ledger, features, new LabEnvironmentCatalog(), clock);
        LabRunQuota runs = new LabRunQuota(new LabFakes.Ledger(), features, clock);
        LabAttemptService base = new LabAttemptService(lessons, labs, releases, attempts, new LabFakes.Workspaces(), new LabRuntimeCatalog(), runs,
                run -> { }, mock(LabReleaseService.class), mock(ILearningProgressService.class), mock(ProgressLookup.class), json, clock);
        LabSessionProperties properties = new LabSessionProperties(SECRET, "ws://gateway:9095/", "http://runner:8094", cap);
        return new LabSessionService(lessons, labs, releases, sessions, gate, base, new LabEnvironmentSnapshots(releases, json, clock),
                new LabEnvironmentCatalog(), minutes, new LabRootAccess(features, new LabEnvironmentCatalog(), clock), events, properties, new LabSessionTickets(properties, json),
                new LabNotificationEvents(notifications, labs, mock(com.cinx.learning.catalog.application.CatalogLookup.class), clock), json, clock);
    }

    private LabRelease publish(LabLesson lab, String hash) throws Exception {
        return releases.save(LabRelease.builder().lessonId(lab.getLessonId()).number(1).contentHash(hash)
                .bundle(json.writeValueAsString(LabBundle.of(lab))).status(LabReleaseStatus.PUBLISHED).createdBy("instructor-1")
                .createdAt(LocalDateTime.of(2026, 11, 15, 7, 0)).build());
    }

    private LabSession only(String sessionId) {
        return sessions.rows.get(sessionId);
    }

    private static ErrorCode codeOf(Throwable t) {
        return ((ErrorCodedException) t).getErrorCode();
    }

    @Test
    void aLearnerHearsAtTenAndAtTwoMinutesLeftOnceEach() {
        LabSessionView view = service.start("u1", LESSON);
        service.onUpdated(view.id(), LabSession.Status.READY, null, null, null, START, START.plus(Duration.ofMinutes(60)));
        assertThat(notifications.sent).as("a machine that started at once is no news").isEmpty();

        clock.advance(Duration.ofMinutes(49));
        service.tick();
        assertThat(notifications.sent).isEmpty();
        clock.advance(Duration.ofMinutes(1));
        service.tick();
        service.tick();
        assertThat(notifications.sent).singleElement().isInstanceOfSatisfying(com.cinx.learning.lab.application.event.LabSessionEnding.class, e -> {
            assertThat(e.minutesLeft()).isEqualTo(10);
            assertThat(e.userId()).isEqualTo("u1");
            assertThat(e.expiresAt()).isEqualTo(START.plus(Duration.ofMinutes(60)));
        });

        clock.advance(Duration.ofMinutes(8));
        service.tick();
        service.tick();
        assertThat(notifications.sent).hasSize(2);
        assertThat(((com.cinx.learning.lab.application.event.LabSessionEnding) notifications.sent.get(1)).minutesLeft()).isEqualTo(2);
        assertThat(only(view.id()).getWarnedMinutes()).isEqualTo(2);
    }

    @Test
    void aSessionThatStartsWithLittleTimeLeftGetsOnlyTheLastWarning() {
        LabSessionView view = service.start("u1", LESSON);
        service.onUpdated(view.id(), LabSession.Status.READY, null, null, null, START, START.plus(Duration.ofMinutes(2)));

        service.tick();

        assertThat(notifications.sent).singleElement()
                .satisfies(e -> assertThat(((com.cinx.learning.lab.application.event.LabSessionEnding) e).minutesLeft()).isEqualTo(2));
    }

    @Test
    void aLearnerWhoWaitedInTheQueueIsToldWhenTheMachineIsReady() throws Exception {
        service = serviceWithCap(1);
        roomForEveryone();
        LabSessionView first = service.start("u1", LESSON);
        clock.advance(Duration.ofSeconds(30));
        LabSessionView second = service.start("u2", LESSON);
        // within the queue's leave limit, so the learner is still waiting
        clock.advance(Duration.ofMinutes(1));
        service.onUpdated(first.id(), LabSession.Status.ENDED, null, LabSession.EndReason.STOPPED, null, null, null);
        Instant now = clock.instant();
        service.onUpdated(second.id(), LabSession.Status.READY, null, null, null, now, now.plus(Duration.ofMinutes(60)));

        assertThat(notifications.sent).singleElement().isInstanceOfSatisfying(com.cinx.learning.lab.application.event.LabSessionReady.class, e -> {
            assertThat(e.userId()).isEqualTo("u2");
            assertThat(e.sessionId()).isEqualTo(second.id());
            assertThat(e.lessonId()).isEqualTo(LESSON);
        });
    }

    @Test
    void aFreeSlotStartsTheMachineAtOnceAndHoldsTheLength() {
        LabSessionView view = service.start("u1", LESSON);

        assertThat(view.status()).isEqualTo(LabSession.Status.STARTING);
        assertThat(view.minutesHeld()).isEqualTo(60);
        assertThat(view.idleMinutes()).isEqualTo(15);
        assertThat(events.starts()).singleElement().satisfies(start -> {
            assertThat(start.sessionId()).isEqualTo(view.id());
            assertThat(start.releaseId()).isEqualTo(published.getId());
            assertThat(start.contentHash()).isEqualTo("hash-1");
            assertThat(start.purpose()).isEqualTo("LEARN");
            assertThat(start.minutes()).isEqualTo(60);
            assertThat(start.idleMinutes()).isEqualTo(15);
            assertThat(start.lessonId()).isEqualTo(LESSON);
        });
        assertThat(ledger.holds).containsEntry(view.id(), "RESERVED");
        assertThat(gate.locks).isPositive();
    }

    @Test
    void aNewSessionStartsOnThePublishedVersionEvenAfterSubmittingOnAnOlderOne() throws Exception {
        LabRelease older = releases.save(LabRelease.builder().lessonId(LESSON).number(0).contentHash("hash-0")
                .bundle(published.getBundle()).status(LabReleaseStatus.RETIRED).createdBy("instructor-1")
                .createdAt(LocalDateTime.of(2026, 11, 14, 7, 0)).build());
        attempts.save(com.cinx.learning.lab.domain.LabAttempt.builder().lessonId(LESSON).releaseId(older.getId()).userId("u1")
                .purpose(com.cinx.learning.lab.domain.LabAttemptPurpose.SUBMIT).status(com.cinx.learning.lab.domain.LabAttemptStatus.DONE)
                .createdAt(LocalDateTime.of(2026, 11, 14, 8, 0)).build());

        LabSessionView view = service.start("u1", LESSON);

        assertThat(only(view.id()).getReleaseId()).isEqualTo(published.getId());
        assertThat(events.starts()).singleElement().satisfies(start -> assertThat(start.releaseId()).isEqualTo(published.getId()));
    }

    @Test
    void theHeldLengthIsShortenedToTheMinutesLeft() {
        ledger.used = 100;

        LabSessionView view = service.start("u1", LESSON);

        assertThat(view.minutesHeld()).isEqualTo(20);
        assertThat(events.starts().get(0).minutes()).isEqualTo(20);
    }

    @Test
    void fewerMinutesLeftThanAStartNeedsRefusesWithoutCreatingASession() {
        ledger.used = 116;

        assertThatThrownBy(() -> service.start("u1", LESSON)).isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.QUOTA_EXCEEDED));
        assertThat(sessions.rows).isEmpty();
        assertThat(events.sent).isEmpty();
    }

    @Test
    void aPlanWithoutMachineMinutesIsNotEntitled() {
        when(features.allowance(eq("free"), eq(LabMinuteQuota.MINUTES), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.start("free", LESSON)).isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED));
        assertThat(sessions.rows).isEmpty();
    }

    @Test
    void anUnreleasedLabCannotStartAMachine() {
        releases.rows.clear();

        assertThatThrownBy(() -> service.start("u1", LESSON)).isInstanceOf(NotFoundException.class);
        assertThat(sessions.rows).isEmpty();
    }

    @Test
    void beyondTheCapLearnersQueueInOrderAndSeeTheirPlace() throws Exception {
        service = serviceWithCap(2);
        roomForEveryone();
        service.start("u1", LESSON);
        service.start("u2", LESSON);
        clock.advance(Duration.ofSeconds(1));
        LabSessionView third = service.start("u3", LESSON);
        clock.advance(Duration.ofSeconds(1));
        LabSessionView fourth = service.start("u4", LESSON);

        assertThat(third.status()).isEqualTo(LabSession.Status.QUEUED);
        assertThat(third.queuePosition()).isEqualTo(1);
        assertThat(fourth.queuePosition()).isEqualTo(2);
        assertThat(events.starts()).hasSize(2);
        assertThat(ledger.holds).doesNotContainKeys(third.id(), fourth.id());
        assertThat(service.get("u4", fourth.id()).queuePosition()).isEqualTo(2);
    }

    @Test
    void whenAMachineEndsTheLongestWaitingLearnerStarts() throws Exception {
        service = serviceWithCap(1);
        LabSessionView first = service.start("u1", LESSON);
        clock.advance(Duration.ofSeconds(1));
        LabSessionView second = service.start("u2", LESSON);
        clock.advance(Duration.ofSeconds(1));
        LabSessionView third = service.start("u3", LESSON);

        service.end("u1", first.id());

        assertThat(only(second.id()).getStatus()).isEqualTo(LabSession.Status.STARTING);
        assertThat(only(third.id()).getStatus()).isEqualTo(LabSession.Status.QUEUED);
        assertThat(service.get("u3", third.id()).queuePosition()).isEqualTo(1);
        assertThat(events.starts()).extracting(r -> r.sessionId()).containsExactly(first.id(), second.id());
        assertThat(events.stops()).extracting(r -> r.sessionId()).containsExactly(first.id());
    }

    @Test
    void aRunnerEndReportAlsoFreesTheSlotForTheQueue() throws Exception {
        service = serviceWithCap(1);
        LabSessionView first = service.start("u1", LESSON);
        service.onUpdated(first.id(), LabSession.Status.READY, null, null, null, START, START.plus(Duration.ofMinutes(60)));
        LabSessionView second = service.start("u2", LESSON);

        service.onUpdated(first.id(), LabSession.Status.ENDED, null, LabSession.EndReason.IDLE, null, null, null);

        assertThat(only(first.id()).getEndReason()).isEqualTo(LabSession.EndReason.IDLE);
        assertThat(only(second.id()).getStatus()).isEqualTo(LabSession.Status.STARTING);
        assertThat(events.stops()).isEmpty();
    }

    @Test
    void theCapIsNeverOverAdmittedAndEveryAdmissionTakesTheGate() {
        roomForEveryone();
        for (int i = 0; i < 8; i++) {
            service.start("u" + i, LESSON);
            assertThat(sessions.countRunning()).isLessThanOrEqualTo(3);
        }

        assertThat(sessions.withStatus(LabSession.Status.QUEUED)).hasSize(5);
        assertThat(events.starts()).hasSize(3);
        assertThat(gate.locks).isGreaterThanOrEqualTo(8);
    }

    @Test
    void aLearnerHasOneLiveSessionAndTheSameLabReturnsIt() {
        LabSessionView first = service.start("u1", LESSON);

        LabSessionView again = service.start("u1", LESSON);

        assertThat(again.id()).isEqualTo(first.id());
        assertThat(sessions.rows).hasSize(1);
        assertThat(events.starts()).hasSize(1);
    }

    @Test
    void startingAnotherLabEndsTheLiveSessionReplacedAndGivesBackItsUnusedHold() {
        LabSessionView first = service.start("u1", LESSON);

        LabSessionView second = service.start("u1", OTHER_LESSON);

        assertThat(only(first.id()).getStatus()).isEqualTo(LabSession.Status.ENDED);
        assertThat(only(first.id()).getEndReason()).isEqualTo(LabSession.EndReason.REPLACED);
        assertThat(ledger.holds).containsEntry(first.id(), "RELEASED");
        assertThat(events.stops()).extracting(r -> r.sessionId()).containsExactly(first.id());
        assertThat(second.status()).isEqualTo(LabSession.Status.STARTING);
        assertThat(sessions.findLiveByUser("u1")).get().extracting(LabSession::getId).isEqualTo(second.id());
    }

    @Test
    void theMinutesUsedAreChargedRoundedUpAtLeastOneAndAtMostWhatWasHeld() {
        roomForEveryone();
        LabSessionView a = service.start("u1", LESSON);
        LabSessionView b = service.start("u2", LESSON);
        LabSessionView c = service.start("u3", LESSON);
        for (LabSessionView v : List.of(a, b, c)) {
            service.onUpdated(v.id(), LabSession.Status.READY, null, null, null, START, START.plus(Duration.ofMinutes(60)));
        }

        clock.advance(Duration.ofSeconds(5));
        service.end("u1", a.id());
        clock.advance(Duration.ofMinutes(7).plusSeconds(25));
        service.end("u2", b.id());
        clock.advance(Duration.ofMinutes(90));
        service.end("u3", c.id());

        assertThat(ledger.charged.get(a.id())).isEqualTo(1);
        assertThat(ledger.charged.get(b.id())).isEqualTo(8);
        assertThat(ledger.charged.get(c.id())).isEqualTo(60);
        assertThat(only(b.id()).getMinutesUsed()).isEqualTo(8);
        assertThat(ledger.used).isEqualTo(69);
        assertThat(ledger.reserved()).isZero();
    }

    @Test
    void aFailedMachineGivesTheHoldBackAndChargesNothing() {
        LabSessionView view = service.start("u1", LESSON);

        service.onUpdated(view.id(), LabSession.Status.FAILED, null, null, "setup exited 2", null, null);

        assertThat(only(view.id()).getStatus()).isEqualTo(LabSession.Status.FAILED);
        assertThat(only(view.id()).getEndReason()).isEqualTo(LabSession.EndReason.FAILED);
        assertThat(only(view.id()).getDetail()).isEqualTo("setup exited 2");
        assertThat(ledger.holds).containsEntry(view.id(), "RELEASED");
        assertThat(ledger.used).isZero();
        assertThat(service.get("u1", view.id()).minutesUsed()).isZero();
    }

    @Test
    void anUpdateThatDoesNotGoForwardIsIgnored() {
        LabSessionView view = service.start("u1", LESSON);

        assertThat(service.onUpdated(view.id(), LabSession.Status.STARTING, LabSession.Stage.SETUP, null, null, null, null)).isTrue();
        assertThat(only(view.id()).getStage()).isEqualTo(LabSession.Stage.SETUP);
        assertThat(service.onUpdated(view.id(), LabSession.Status.READY, null, null, null, START, START.plus(Duration.ofMinutes(60)))).isTrue();
        assertThat(service.onUpdated(view.id(), LabSession.Status.STARTING, LabSession.Stage.PULLING, null, null, null, null)).isFalse();
        assertThat(only(view.id()).getStatus()).isEqualTo(LabSession.Status.READY);
        assertThat(service.onUpdated(view.id(), LabSession.Status.ENDED, null, LabSession.EndReason.EXPIRED, null, null, null)).isTrue();
        assertThat(service.onUpdated(view.id(), LabSession.Status.READY, null, null, null, START, START)).isFalse();
        assertThat(service.onUpdated(view.id(), LabSession.Status.FAILED, null, null, "late", null, null)).isFalse();
        assertThat(only(view.id()).getStatus()).isEqualTo(LabSession.Status.ENDED);
        assertThat(only(view.id()).getEndReason()).isEqualTo(LabSession.EndReason.EXPIRED);
        assertThat(service.onUpdated("unknown", LabSession.Status.READY, null, null, null, START, START)).isFalse();
    }

    @Test
    void aQueuedSessionTakesNoRunnerUpdate() throws Exception {
        service = serviceWithCap(1);
        service.start("u1", LESSON);
        LabSessionView queued = service.start("u2", LESSON);

        assertThat(service.onUpdated(queued.id(), LabSession.Status.READY, null, null, null, START, START)).isFalse();
        assertThat(only(queued.id()).getStatus()).isEqualTo(LabSession.Status.QUEUED);
    }

    @Test
    void readyCarriesTheRunnersExpiryOrFallsBackToTheHeldLength() {
        LabSessionView a = service.start("u1", LESSON);
        LabSessionView b = service.start("u2", LESSON);

        service.onUpdated(a.id(), LabSession.Status.READY, null, null, null, START, START.plus(Duration.ofMinutes(45)));
        service.onUpdated(b.id(), LabSession.Status.READY, null, null, null, START, null);

        assertThat(only(a.id()).getExpiresAt()).isEqualTo(LocalDateTime.of(2026, 11, 15, 8, 45));
        assertThat(only(b.id()).getExpiresAt()).isEqualTo(LocalDateTime.of(2026, 11, 15, 9, 0));
        assertThat(only(a.id()).getStage()).isNull();
    }

    @Test
    void theReaperEndsAMachineTwoMinutesAfterItsExpiryAndSendsStop() {
        LabSessionView view = service.start("u1", LESSON);
        service.onUpdated(view.id(), LabSession.Status.READY, null, null, null, START, START.plus(Duration.ofMinutes(60)));

        clock.advance(Duration.ofMinutes(61));
        assertThat(service.tick()).isZero();
        clock.advance(Duration.ofMinutes(2));
        assertThat(service.tick()).isEqualTo(1);

        assertThat(only(view.id()).getStatus()).isEqualTo(LabSession.Status.ENDED);
        assertThat(only(view.id()).getEndReason()).isEqualTo(LabSession.EndReason.EXPIRED);
        assertThat(events.stops()).extracting(r -> r.sessionId()).containsExactly(view.id());
        assertThat(ledger.charged.get(view.id())).isEqualTo(60);
    }

    @Test
    void aMachineStillStartingAfterTenMinutesFailsAndIsStopped() {
        LabSessionView view = service.start("u1", LESSON);

        clock.advance(Duration.ofMinutes(9));
        assertThat(service.tick()).isZero();
        clock.advance(Duration.ofMinutes(2));
        service.tick();

        assertThat(only(view.id()).getStatus()).isEqualTo(LabSession.Status.FAILED);
        assertThat(events.stops()).extracting(r -> r.sessionId()).containsExactly(view.id());
        assertThat(ledger.holds).containsEntry(view.id(), "RELEASED");
    }

    @Test
    void aQueuedLearnerWhoStopsAskingLeavesTheQueueAndNobodyStartsForThem() throws Exception {
        service = serviceWithCap(1);
        LabSessionView first = service.start("u1", LESSON);
        LabSessionView gone = service.start("u2", LESSON);
        LabSessionView staying = service.start("u3", LESSON);

        clock.advance(Duration.ofSeconds(100));
        service.get("u3", staying.id());
        clock.advance(Duration.ofSeconds(30));
        service.tick();
        assertThat(only(gone.id()).getStatus()).isEqualTo(LabSession.Status.ENDED);
        assertThat(only(gone.id()).getEndReason()).isEqualTo(LabSession.EndReason.IDLE);
        assertThat(only(staying.id()).getStatus()).isEqualTo(LabSession.Status.QUEUED);

        service.end("u1", first.id());
        assertThat(only(staying.id()).getStatus()).isEqualTo(LabSession.Status.STARTING);
        assertThat(events.starts()).extracting(r -> r.sessionId()).doesNotContain(gone.id());
    }

    @Test
    void theTickStartsQueuedLearnersWhenASlotIsFree() throws Exception {
        service = serviceWithCap(1);
        service.start("u1", LESSON);
        LabSessionView queued = service.start("u2", LESSON);
        sessions.rows.values().stream().filter(s -> s.getUserId().equals("u1")).forEach(s -> s.setStatus(LabSession.Status.ENDED));

        service.tick();

        assertThat(only(queued.id()).getStatus()).isEqualTo(LabSession.Status.STARTING);
    }

    @Test
    void onlyTheOwnerReadsEndsOrTicketsASession() {
        LabSessionView view = service.start("u1", LESSON);

        assertThatThrownBy(() -> service.get("u2", view.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.end("u2", view.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.ticket("u2", view.id())).isInstanceOf(NotFoundException.class);
        assertThat(only(view.id()).getStatus()).isEqualTo(LabSession.Status.STARTING);
    }

    @Test
    void endingAnEndedSessionIsHarmless() {
        LabSessionView view = service.start("u1", LESSON);
        service.end("u1", view.id());
        int sent = events.sent.size();

        LabSessionView again = service.end("u1", view.id());

        assertThat(again.status()).isEqualTo(LabSession.Status.ENDED);
        assertThat(events.sent).hasSize(sent);
    }

    @Test
    void aTicketNeedsAReadyMachine() {
        LabSessionView view = service.start("u1", LESSON);

        assertThatThrownBy(() -> service.ticket("u1", view.id())).isInstanceOf(BadRequestException.class);
    }

    @Test
    void theSocketAndPreviewTicketsCarryAnHmacTheRunnerCanVerify() throws Exception {
        LabSessionView view = service.start("u1", LESSON);
        service.onUpdated(view.id(), LabSession.Status.READY, null, null, null, START, START.plus(Duration.ofMinutes(60)));
        clock.advance(Duration.ofMinutes(5));

        LabSessionTicketView ticket = service.ticket("u1", view.id());

        assertThat(ticket.expiresAt()).isEqualTo(Instant.parse("2026-11-15T08:06:00Z"));
        String socket = ticket.socketUrl();
        assertThat(socket).startsWith("ws://gateway:9095/lab-sessions/" + view.id() + "/socket?ticket=");
        JsonNode socketClaims = verified(socket.substring(socket.indexOf("ticket=") + 7));
        assertThat(socketClaims.get("sid").asText()).isEqualTo(view.id());
        assertThat(socketClaims.get("uid").asText()).isEqualTo("u1");
        assertThat(socketClaims.get("p").asText()).isEqualTo("socket");
        assertThat(socketClaims.get("exp").asLong()).isEqualTo(Instant.parse("2026-11-15T08:06:00Z").getEpochSecond());
        assertThat(Base64.getUrlDecoder().decode(socketClaims.get("n").asText())).hasSize(16);

        String preview = ticket.previewUrl();
        assertThat(preview).startsWith("http://runner:8094/preview/" + view.id() + "/").endsWith("/");
        String previewTicket = preview.substring(("http://runner:8094/preview/" + view.id() + "/").length(), preview.length() - 1);
        JsonNode previewClaims = verified(previewTicket);
        assertThat(previewClaims.get("p").asText()).isEqualTo("preview");
        assertThat(previewClaims.get("exp").asLong()).isEqualTo(Instant.parse("2026-11-15T09:00:00Z").getEpochSecond());
        assertThat(previewClaims.get("port").asInt()).isEqualTo(80);
        assertThat(ticket.previews()).singleElement().satisfies(p -> {
            assertThat(p.port()).isEqualTo(80);
            assertThat(p.label()).isEqualTo("Trang web");
            assertThat(p.url()).isEqualTo(preview);
        });
        assertThat(service.ticket("u1", view.id()).socketUrl()).isNotEqualTo(socket);
    }

    @Test
    void theArchiveTicketIsOneArchiveKindTicketThroughTheGatewayForAReadySessionOnly() throws Exception {
        LabSessionView view = service.start("u1", LESSON);
        assertThatThrownBy(() -> service.archiveTicket("u1", view.id())).isInstanceOf(BadRequestException.class);
        service.onUpdated(view.id(), LabSession.Status.READY, null, null, null, START, START.plus(Duration.ofMinutes(60)));
        assertThatThrownBy(() -> service.archiveTicket("u2", view.id())).isInstanceOf(NotFoundException.class);

        var archive = service.archiveTicket("u1", view.id());

        String prefix = "http://gateway:9095/lab-sessions/" + view.id() + "/archive?ticket=";
        assertThat(archive.archiveUrl()).startsWith(prefix);
        JsonNode claims = verified(archive.archiveUrl().substring(prefix.length()));
        assertThat(claims.get("p").asText()).isEqualTo("archive");
        assertThat(claims.get("uid").asText()).isEqualTo("u1");
        assertThat(archive.expiresAt()).isEqualTo(START.plusSeconds(60));
    }

    @Test
    void aLabWithoutAPreviewPortGetsNoPreviewUrl() {
        LabSessionView view = service.start("u1", OTHER_LESSON);
        service.onUpdated(view.id(), LabSession.Status.READY, null, null, null, START, null);

        assertThat(service.ticket("u1", view.id()).previewUrl()).isNull();
        assertThat(service.ticket("u1", view.id()).previews()).isEmpty();
    }

    /** Checks a ticket the way the runner does: the payload string as sent is what the HMAC covers */
    private JsonNode verified(String ticket) throws Exception {
        String[] parts = ticket.split("\\.");
        assertThat(parts).hasSize(2);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] expected = mac.doFinal(parts[0].getBytes(StandardCharsets.UTF_8));
        assertThat(parts[1]).isEqualTo(Base64.getUrlEncoder().withoutPadding().encodeToString(expected));
        assertThat(parts[0] + parts[1]).doesNotContain("=").doesNotContain("+").doesNotContain("/");
        return json.readTree(Base64.getUrlDecoder().decode(parts[0]));
    }

    @Test
    void anInstructorsTestMachineHoldsTestMinutesHasALongerIdleLimitAndCountsTowardTheCap() throws Exception {
        service = serviceWithCap(1);
        LabLesson draft = labs.findById(LESSON).orElseThrow();

        LabSessionView machine = service.startTestMachine("instructor-1", COURSE, LESSON);
        LabSessionView learner = service.start("u1", LESSON);

        verify(lessons).ensureLessonInstructor("instructor-1", COURSE, LESSON, LessonType.LAB);
        assertThat(machine.status()).isEqualTo(LabSession.Status.STARTING);
        assertThat(machine.idleMinutes()).isEqualTo(30);
        assertThat(only(machine.id()).getPurpose()).isEqualTo(LabSession.Purpose.AUTHOR);
        assertThat(ledger.holds).containsEntry(machine.id(), "RESERVED");
        assertThat(ledger.periods.get(machine.id())).startsWith("TM:");
        assertThat(only(machine.id()).getMinutesHeld()).isEqualTo(60);
        assertThat(events.starts().get(0).purpose()).isEqualTo("AUTHOR");
        assertThat(only(machine.id()).getReleaseId()).isNotEqualTo(published.getId());
        assertThat(releases.rows.get(only(machine.id()).getReleaseId()).getContentHash()).isEqualTo(draft.getDraftHash());
        assertThat(releases.rows.get(only(machine.id()).getReleaseId()).getStatus()).isEqualTo(LabReleaseStatus.CANDIDATE);
        assertThat(learner.status()).isEqualTo(LabSession.Status.QUEUED);
    }

    @Test
    void endingATestMachineChargesTheMinutesUsedAndAskingAgainOnTheSameDraftReturnsIt() {
        LabSessionView machine = service.startTestMachine("instructor-1", COURSE, LESSON);
        service.onUpdated(machine.id(), LabSession.Status.READY, null, null, null, START, null);

        assertThat(service.startTestMachine("instructor-1", COURSE, LESSON).id()).isEqualTo(machine.id());
        clock.advance(Duration.ofMinutes(10));
        service.end("instructor-1", machine.id());

        assertThat(ledger.holds).containsEntry(machine.id(), "SETTLED");
        assertThat(only(machine.id()).getMinutesUsed()).isEqualTo(10);
        assertThat(ledger.charged).containsEntry(machine.id(), 10L);
        assertThat(events.stops()).hasSize(1);
    }

    @Test
    void theTestMachineIsForCourseEditorsOnly() {
        org.mockito.Mockito.doThrow(new com.cinx.common.exception.ForbiddenException("not an editor")).when(lessons)
                .ensureLessonInstructor("u9", COURSE, LESSON, LessonType.LAB);

        assertThatThrownBy(() -> service.startTestMachine("u9", COURSE, LESSON)).isInstanceOf(com.cinx.common.exception.ForbiddenException.class);
        assertThat(sessions.rows).isEmpty();
        verify(features, org.mockito.Mockito.never()).allowance(eq("u9"), any(), any());
    }

    @Test
    void aTestMachineIsRefusedUnderFiveTestMinutesLeftAndHoldsNothing() {
        ledger.used = 116;

        assertThatThrownBy(() -> service.startTestMachine("instructor-1", COURSE, LESSON)).isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.QUOTA_EXCEEDED));
        assertThat(sessions.rows).isEmpty();
        assertThat(ledger.holds).isEmpty();
        ledger.used = 115;
        assertThat(service.startTestMachine("instructor-1", COURSE, LESSON).status()).isEqualTo(LabSession.Status.STARTING);
        assertThat(ledger.held.values()).containsExactly(5L);
    }

    @Test
    void aPlanWithoutTestMachineMinutesIsNotEntitledToATestMachineButStillToLearnerMinutes() {
        when(features.allowance(any(), eq(LabMinuteQuota.TEST_MINUTES), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.startTestMachine("instructor-1", COURSE, LESSON)).isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED));
        assertThat(sessions.rows).isEmpty();
        assertThat(service.start("u1", LESSON).status()).isEqualTo(LabSession.Status.STARTING);
        assertThat(ledger.periods.values()).allMatch(p -> p.startsWith("CM:"));
    }

    @Test
    void aQueuedTestMachineWhoseMinutesRanOutFailsWithoutAHold() throws Exception {
        service = serviceWithCap(1);
        LabSessionView learner = service.start("u1", LESSON);
        LabSessionView machine = service.startTestMachine("instructor-1", COURSE, LESSON);
        assertThat(machine.status()).isEqualTo(LabSession.Status.QUEUED);
        when(features.allowance(any(), eq(LabMinuteQuota.TEST_MINUTES), any())).thenReturn(Optional.of(0L));

        service.end("u1", learner.id());

        assertThat(only(machine.id()).getStatus()).isEqualTo(LabSession.Status.FAILED);
        assertThat(only(machine.id()).getDetail()).isEqualTo("No test machine minutes left");
        assertThat(ledger.periods.get(machine.id())).isNull();
    }

    @Test
    void aRootLabsTestMachineNeedsTheRootFeatureAndAStandardOneDoesNot() {
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(false);

        assertThatThrownBy(() -> service.startTestMachine("instructor-1", COURSE, LESSON)).isInstanceOf(com.cinx.common.exception.ForbiddenException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED));
        assertThat(sessions.rows).isEmpty();

        labs.rows.get(LESSON).setMachineProfile(com.cinx.learning.lab.domain.LabMachineProfile.STANDARD);
        labs.rows.get(LESSON).setSetupScript("");
        assertThat(service.startTestMachine("instructor-1", COURSE, LESSON).status()).isEqualTo(LabSession.Status.STARTING);
    }

    @Test
    void aLabWithoutAMachineHasNoSessions() {
        List<LabRelease> none = new ArrayList<>();
        assertThat(none).isEmpty();
        LabLesson code = LabLesson.builder().lessonId("code-lesson").courseId(COURSE).build();
        labs.save(code);

        assertThatThrownBy(() -> service.start("u1", "code-lesson")).isInstanceOf(BadRequestException.class);
    }
}
