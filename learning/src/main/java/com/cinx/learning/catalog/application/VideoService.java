package com.cinx.learning.catalog.application;

import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.shared.domain.LessonType;
import com.cinx.learning.catalog.application.command.CreateVideoLessonCommand;
import com.cinx.learning.catalog.application.command.UpdateVideoLessonCommand;
import com.cinx.learning.catalog.application.query.LectureVideoView;
import com.cinx.learning.catalog.application.query.VideoLessonView;
import com.cinx.learning.catalog.application.mapper.VideoLessonMapper;
import com.cinx.learning.catalog.domain.SubtitleTrack;
import com.cinx.learning.catalog.domain.VideoLesson;
import com.cinx.learning.catalog.domain.SubtitleTrackRepository;
import com.cinx.learning.catalog.domain.VideoLessonRepository;
import com.cinx.learning.catalog.domain.VideoQuestionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class VideoService implements IVideoService {
    private final VideoLessonRepository videoLessonRepository;
    private final VideoLessonMapper videoLessonMapper;
    private final VideoQuestionRepository videoQuestionRepository;
    private final SubtitleTrackRepository subtitleTrackRepository;
    private final ObjectStorage objectStorage;
    private final ISubtitleJobService subtitleJobService;
    private final TranscriptChanges transcriptChanges;
    private final ILessonService lessonService;
    private final ICourseAccessService courseAccessService;

    @Value("${aws.s3.cdn-url}")
    private String cdnUrl;

    @Override
    public VideoLessonView getVideoByLessonId(String currentUserId, String courseId, String lessonId) {
        lessonService.ensureCanReadLessonContent(currentUserId, courseId, lessonId, LessonType.VIDEO);
        return getVideoOrThrow(lessonId, courseAccessService.canManageCourse(currentUserId, courseId));
    }

    @Override
    public VideoLessonView getReadableVideoByLessonId(String currentUserId, String courseId, String lessonId) {
        lessonService.ensureCanReadLessonContent(currentUserId, courseId, lessonId, LessonType.VIDEO);
        return getVideoOrThrow(lessonId, courseAccessService.canManageCourse(currentUserId, courseId));
    }

    @Override
    public LectureVideoView getLectureVideo(String courseId, String lessonId) {
        boolean preview = lessonService.isPreviewVideoLesson(courseId, lessonId);
        return new LectureVideoView(getVideoOrThrow(lessonId, false).videoUrl(), preview);
    }

    /** Subtitle tracks waiting for review are listed only for someone who manages the course. */
    private VideoLessonView getVideoOrThrow(String lessonId, boolean includeUnreviewed) {
        List<SubtitleTrack> subtitles = subtitleTrackRepository.findByVideoLessonLessonIdOrderByIsDefaultDescLanguageCodeAsc(lessonId)
                .stream()
                .filter(track -> includeUnreviewed || track.isVisibleToLearners())
                .toList();
        return videoLessonRepository.findByLessonId(lessonId)
                .map(video -> videoLessonMapper.toDto(video, subtitles,
                        videoQuestionRepository.findByVideoLessonLessonIdOrderByTimestampSecondsAsc(lessonId).size()))
                .orElseThrow(() -> new NotFoundException("Video not found for lessonId: " + lessonId));
    }

    @Override
    public void createVideo(String currentUserId, String courseId, String lessonId, CreateVideoLessonCommand request) {
        lessonService.ensureLessonInstructor(currentUserId, courseId, lessonId, LessonType.VIDEO);
        videoLessonRepository.findByLessonId(lessonId).ifPresentOrElse(existing -> {
            throw new AlreadyExistException(ErrorCode.RESOURCE_ALREADY_EXISTS, "Video already exists for lessonId: " + lessonId);
        },() -> {
            var videoLesson = videoLessonMapper.toModel(request);
            videoLesson.setLessonId(lessonId);
            videoLesson.setVideoUrl(cdnUrl + "/" + request.getFileKey());
            videoLessonRepository.save(videoLesson);
        });
    }

    @Override
    @Transactional
    public void updateVideo(String currentUserId, String courseId, String lessonId, UpdateVideoLessonCommand request) {
        lessonService.ensureLessonInstructor(currentUserId, courseId, lessonId, LessonType.VIDEO);
        VideoLesson existing = videoLessonRepository.findByLessonId(lessonId)
                .orElseThrow(() -> new NotFoundException("Video not found for lessonId: " + lessonId));
        boolean newFile = request.getFileKey() != null && !request.getFileKey().equals(existing.getFileKey());
        videoLessonMapper.partialUpdate(existing, request);
        if (request.getFileKey() != null) {
            existing.setVideoUrl(cdnUrl + "/" + request.getFileKey());
        }
        if (newFile) {
            // A replacement invalidates every subtitle and question tied to the previous footage.
            existing.setAiAssisted(false);
            clearContentForReplacedVideo(lessonId, request.getFileKey());
        }
        videoLessonRepository.save(existing);
    }

    private void clearContentForReplacedVideo(String lessonId, String newFileKey) {
        subtitleJobService.invalidateForVideoReplacement(lessonId);
        List<SubtitleTrack> tracks = subtitleTrackRepository.findByVideoLessonLessonIdOrderByIsDefaultDescLanguageCodeAsc(lessonId);
        List<String> fileKeys = new ArrayList<>();
        for (SubtitleTrack track : tracks) {
            fileKeys.add(track.getFileKey());
            fileKeys.add(track.getOriginalFileKey());
            fileKeys.add(track.getWordConfidenceFileKey());
            fileKeys.add(track.getAiOriginalFileKey());
        }
        VideoLesson current = videoLessonRepository.findByLessonId(lessonId).orElse(null);
        if (current != null && current.getFileKey() != null && !current.getFileKey().equals(newFileKey)) {
            fileKeys.add(current.getFileKey());
        }
        subtitleTrackRepository.deleteAll(tracks);
        if (!fileKeys.isEmpty()) objectStorage.deleteObjects(fileKeys.stream().filter(key -> key != null && !key.isBlank()).distinct().toList());
        if (!tracks.isEmpty()) transcriptChanges.trackChanged(lessonId);
        videoQuestionRepository.deleteAll(videoQuestionRepository.findByVideoLessonLessonIdOrderByTimestampSecondsAsc(lessonId));
    }

    @Override
    @Transactional
    public void attachAiVideo(String lessonId, String fileKey, String fileName, String fileType, Long fileSize,
                              Integer durationSeconds, boolean replace) {
        VideoLesson video = videoLessonRepository.findByLessonId(lessonId).orElse(null);
        boolean replacingFile = video != null && video.getFileKey() != null && !video.getFileKey().isBlank()
                && !video.getFileKey().equals(fileKey);
        if (replacingFile && !replace) {
            throw new ConflictException(ErrorCode.RESOURCE_ALREADY_EXISTS, "LESSON_HAS_FILE");
        }
        if (replacingFile) clearContentForReplacedVideo(lessonId, fileKey);
        if (video == null) {
            video = VideoLesson.builder().lessonId(lessonId).build();
        }
        video.setFileKey(fileKey);
        video.setVideoUrl(cdnUrl + "/" + fileKey);
        video.setFileName(fileName);
        video.setFileType(fileType);
        video.setFileSize(fileSize);
        video.setDuration(durationSeconds);
        video.setAiAssisted(true);
        // no subtitle job: the build brings subtitles of its own and no subtitle minutes are spent
        videoLessonRepository.save(video);
    }
}

