package com.cinx.learning.catalog.application;

import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.shared.domain.LessonType;
import com.cinx.learning.catalog.application.command.CreateAssignmentLessonCommand;
import com.cinx.learning.catalog.application.command.UpdateAssignmentLessonCommand;
import com.cinx.learning.catalog.application.query.AssignmentLessonView;
import com.cinx.learning.catalog.application.mapper.AssignmentMapper;
import com.cinx.learning.catalog.domain.AssignmentAttachment;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import org.springframework.transaction.annotation.Transactional;
import com.cinx.learning.catalog.domain.AssignmentLessonRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AssignmentService implements IAssignmentService {
    private final AssignmentLessonRepository assignmentLessonRepository;
    private final AssignmentMapper assignmentMapper;
    private final ILessonService lessonService;

    @Value("${aws.s3.cdn-url}")
    private String cdnUrl;

    @Override
    public AssignmentLessonView getAssignmentByLessonId(String currentUserId, String courseId, String lessonId) {
        lessonService.ensureCanReadLessonContent(currentUserId, courseId, lessonId, LessonType.ASSIGNMENT);
        return assignmentLessonRepository.findByLessonId(lessonId)
                .map(assignmentMapper::toDto)
                .orElseThrow(() -> new NotFoundException("Assignment not found for lessonId: " + lessonId));
    }

    @Override
    public void createAssignment(String currentUserId, String courseId, String lessonId, CreateAssignmentLessonCommand request) {
        lessonService.ensureLessonInstructor(currentUserId, courseId, lessonId, LessonType.ASSIGNMENT);
        assignmentLessonRepository.findByLessonId(lessonId).ifPresentOrElse(existing -> {
            throw new AlreadyExistException(ErrorCode.RESOURCE_ALREADY_EXISTS, "Assignment already exists for lessonId: " + lessonId);
        },() -> {
            var assignmentLesson = assignmentMapper.toModel(request);
            assignmentLesson.setLessonId(lessonId);
            if (assignmentLesson.getAttachments() != null) {
                var unique = new LinkedHashMap<String, AssignmentAttachment>();
                for (var file : assignmentLesson.getAttachments()) {
                    file.setAttachmentUrl(cdnUrl + "/" + file.getFileKey());
                    // The parent mapper links new children. A JPA reference by id would
                    // point to a lesson row that does not exist yet during merge.
                    unique.putIfAbsent(file.getFileKey(), file);
                }
                assignmentLesson.setAttachments(new ArrayList<>(unique.values()));
            }
            assignmentLessonRepository.save(assignmentLesson);
        });
    }

    @Override
    @Transactional
    public void updateAssignment(String currentUserId, String courseId, String lessonId, UpdateAssignmentLessonCommand request) {
        lessonService.ensureLessonInstructor(currentUserId, courseId, lessonId, LessonType.ASSIGNMENT);
        assignmentLessonRepository.findByLessonId(lessonId).ifPresentOrElse(existing -> {
            // The PUT payload has no row ids. Keep persisted children by storage key so
            // ChildSync can distinguish retained files from additions and orphans.
            var retained = new LinkedHashMap<String, AssignmentAttachment>();
            existing.getAttachments().forEach(file -> retained.putIfAbsent(file.getFileKey(), file));
            assignmentMapper.partialUpdate(existing, request);
            if (request.getAttachments() != null) {
                var wanted = new LinkedHashMap<String, AssignmentAttachment>();
                for (var file : existing.getAttachments()) {
                    file.setAssignmentLessonId(lessonId);
                    file.setAttachmentUrl(cdnUrl + "/" + file.getFileKey());
                    wanted.putIfAbsent(file.getFileKey(), retained.getOrDefault(file.getFileKey(), file));
                }
                existing.setAttachments(new ArrayList<>(wanted.values()));
            }
            assignmentLessonRepository.save(existing);
        },() -> {
            throw new NotFoundException("Assignment not found for lessonId: " + lessonId);
        });
    }
}

