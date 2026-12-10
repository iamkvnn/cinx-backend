package com.cinx.learning.catalog.application;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.learning.catalog.application.command.AiBuildCompletedCommand;
import com.cinx.learning.catalog.application.command.SaveInstructorVoiceCommand;
import com.cinx.learning.catalog.application.event.LessonBuildRequestedEvent;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.InstructorVoiceUploadView;
import com.cinx.learning.catalog.application.query.InstructorVoiceView;
import com.cinx.learning.catalog.application.query.UserView;
import com.cinx.learning.catalog.domain.InstructorVoice;
import com.cinx.learning.catalog.domain.InstructorVoiceRepository;
import com.cinx.learning.catalog.domain.InstructorVoiceStatus;
import com.cinx.learning.shared.application.UpstreamCallException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * An instructor's own voice: one recording per user, usable only by them and only while a course they edit belongs to a
 * Studio owner. Saving asks the render worker for a preview sentence in the cloned voice; that build holds no minutes
 * and has no AiLessonBuild row, so the author is told by the voice's status, not by a notification.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InstructorVoiceService implements IInstructorVoiceService {
    static final String WAV = "audio/wav";
    static final double MIN_SECONDS = 5;
    static final double MAX_SECONDS = 60;
    static final String SAMPLE_TITLE = "Giọng của tôi";
    static final String SAMPLE_NARRATION =
            "Xin chào, đây là giọng của tôi. Từ hôm nay, các bài giảng của tôi trên Cinx sẽ được đọc bằng giọng này.";
    private static final int MAX_ERROR = 500;

    private final InstructorVoiceRepository voices;
    private final CatalogLookup catalogLookup;
    private final AiVideoMinuteService minutes;
    private final InstructorDirectory instructors;
    private final ObjectStorage storage;
    private final CourseEvents events;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public InstructorVoiceView get(String currentUserId) {
        // always the sentence to read next, so a re-recording shows today's name
        String consent = consentText(currentUserId);
        boolean allowed = allowed(currentUserId);
        return voices.findByUserId(currentUserId).map(voice -> view(voice, allowed, consent))
                .orElseGet(() -> new InstructorVoiceView(allowed, "NONE", consent, null, null, null));
    }

    @Override
    public InstructorVoiceUploadView createUploadUrl(String currentUserId, String contentType) {
        if (!WAV.equals(contentType)) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "Only audio/wav recordings are accepted");
        }
        ensureAllowed(currentUserId);
        String fileKey = prefix(currentUserId) + UUID.randomUUID() + ".wav";
        // the recording is biometric data: signed without the public-read ACL the course media use
        return new InstructorVoiceUploadView(storage.generatePrivatePresignedUrl(fileKey, WAV), fileKey);
    }

    @Override
    @Transactional
    public InstructorVoiceView save(String currentUserId, SaveInstructorVoiceCommand command) {
        ensureAllowed(currentUserId);
        String fileKey = command == null ? null : command.fileKey();
        // a key outside the caller's own prefix is somebody else's recording or no upload of ours
        if (fileKey == null || !fileKey.startsWith(prefix(currentUserId)) || fileKey.contains("..") || !fileKey.endsWith(".wav")) {
            throw new ForbiddenException(ErrorCode.NOT_RESOURCE_OWNER, "That recording is not yours");
        }
        Double seconds = command.durationSeconds();
        if (seconds == null || seconds.isNaN() || seconds < MIN_SECONDS || seconds > MAX_SECONDS) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST,
                    "The recording must run between " + (int) MIN_SECONDS + " and " + (int) MAX_SECONDS + " seconds");
        }
        Optional<InstructorVoice> previous = voices.findByUserId(currentUserId);
        String buildId = UUID.randomUUID().toString();
        String previewKey = previewKey(currentUserId, buildId);
        LocalDateTime now = LocalDateTime.now(clock);
        String consent = consentText(currentUserId);
        InstructorVoice saved = voices.save(InstructorVoice.builder().userId(currentUserId).sampleKey(fileKey)
                .consentText(consent).status(InstructorVoiceStatus.PROCESSING).sampleBuildId(buildId)
                .createdAt(now).updatedAt(now).build());
        events.publishLessonBuildRequested(new LessonBuildRequestedEvent(buildId, "", "", "VOICE_SAMPLE", "vi", "own", fileKey,
                SAMPLE_TITLE, 1, List.of(sampleScene()), new LessonBuildRequestedEvent.OutputKeys(null, null, null, null, previewKey)));
        // BR-AIC-24: the new recording replaces the old one, so the old objects go
        previous.ifPresent(old -> deleteAfterCommit(objectKeys(old, fileKey)));
        return view(saved, true, consent);
    }

    @Override
    @Transactional
    public void delete(String currentUserId) {
        voices.findByUserId(currentUserId).ifPresent(voice -> {
            voices.deleteByUserId(currentUserId);
            deleteAfterCommit(objectKeys(voice, null));
        });
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> readySampleKey(String currentUserId) {
        return voices.findByUserId(currentUserId).filter(voice -> voice.getStatus() == InstructorVoiceStatus.READY)
                .map(InstructorVoice::getSampleKey);
    }

    @Override
    @Transactional
    public boolean sampleCompleted(AiBuildCompletedCommand result) {
        Optional<InstructorVoice> found = result.buildId() == null ? Optional.empty() : voices.findBySampleBuildId(result.buildId());
        if (found.isEmpty()) {
            return false;
        }
        InstructorVoice voice = found.get();
        if (voice.getStatus() != InstructorVoiceStatus.PROCESSING) {
            return true;
        }
        String expected = previewKey(voice.getUserId(), voice.getSampleBuildId());
        boolean audio = result.files() != null && result.files().stream()
                .anyMatch(file -> "audio".equals(file.role()) && expected.equals(file.key()));
        if (audio) {
            voice.setStatus(InstructorVoiceStatus.READY);
            voice.setPreviewKey(expected);
            voice.setError(null);
        } else {
            voice.setStatus(InstructorVoiceStatus.FAILED);
            voice.setError("INVALID_RESULT: no audio file at the key the request named");
        }
        voice.setUpdatedAt(LocalDateTime.now(clock));
        voices.save(voice);
        return true;
    }

    @Override
    @Transactional
    public boolean sampleFailed(String buildId, String code, String message) {
        Optional<InstructorVoice> found = buildId == null ? Optional.empty() : voices.findBySampleBuildId(buildId);
        if (found.isEmpty()) {
            return false;
        }
        InstructorVoice voice = found.get();
        if (voice.getStatus() == InstructorVoiceStatus.PROCESSING) {
            voice.setStatus(InstructorVoiceStatus.FAILED);
            String text = message == null || message.isBlank() ? code : code + ": " + message;
            voice.setError(text == null ? null : text.length() <= MAX_ERROR ? text : text.substring(0, MAX_ERROR));
            voice.setUpdatedAt(LocalDateTime.now(clock));
            voices.save(voice);
        }
        return true;
    }

    /** BR-AIC-25: the caller edits at least one course whose owner's plan grants AI video minutes. */
    private boolean allowed(String userId) {
        Set<String> owners = new LinkedHashSet<>();
        if (!catalogLookup.courseIdsOfInstructor(userId).isEmpty()) {
            owners.add(userId);
        }
        List<String> memberOf = catalogLookup.activeMembershipsOf(userId).stream()
                .filter(membership -> membership.getRole() != null && membership.getRole().canEdit())
                .map(membership -> membership.getCourseId()).toList();
        if (!memberOf.isEmpty()) {
            catalogLookup.courses(memberOf).stream().map(CourseInfo::getInstructorId).forEach(owners::add);
        }
        return owners.stream().anyMatch(minutes::videoAllowedFor);
    }

    private void ensureAllowed(String userId) {
        if (!allowed(userId)) {
            throw new BadRequestException(ErrorCode.FEATURE_NOT_ENTITLED, "Your own voice is not part of any plan you teach under",
                    Map.of("reason", "NOT_IN_PLAN"));
        }
    }

    /** With the instructor's name when the user service gives one; the sentence still stands without it. */
    private String consentText(String userId) {
        String name = null;
        try {
            ApiResponse<UserView> profile = instructors.getInstructorById(userId);
            name = profile == null || profile.data() == null ? null : profile.data().name();
        } catch (UpstreamCallException e) {
            log.warn("Voice consent text without a name userId={}", userId);
        }
        return (name == null || name.isBlank() ? "Tôi" : "Tôi là " + name.trim() + ", tôi")
                + " đồng ý để Cinx dùng giọng của tôi đọc bài giảng của tôi.";
    }

    private InstructorVoiceView view(InstructorVoice voice, boolean allowed, String consent) {
        String preview = voice.getStatus() == InstructorVoiceStatus.READY && voice.getPreviewKey() != null
                ? storage.publicUrl(voice.getPreviewKey()) : null;
        return new InstructorVoiceView(allowed, voice.getStatus().name(), consent, preview, voice.getError(), voice.getUpdatedAt());
    }

    private static JsonNode sampleScene() {
        return JsonNodeFactory.instance.objectNode().put("id", "s1").put("kind", "title")
                .put("heading", SAMPLE_TITLE).put("narration", SAMPLE_NARRATION);
    }

    private static String prefix(String userId) {
        return "instructors/" + userId + "/voice/";
    }

    private static String previewKey(String userId, String buildId) {
        return prefix(userId) + buildId + "-preview.wav";
    }

    private static List<String> objectKeys(InstructorVoice voice, String except) {
        return Stream.of(voice.getSampleKey(), voice.getPreviewKey())
                .filter(key -> key != null && !key.equals(except)).toList();
    }

    /** Objects cannot roll back, so they go only once the row change is final. */
    private void deleteAfterCommit(List<String> keys) {
        if (keys.isEmpty()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            storage.deleteObjects(keys);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                storage.deleteObjects(keys);
            }
        });
    }
}
