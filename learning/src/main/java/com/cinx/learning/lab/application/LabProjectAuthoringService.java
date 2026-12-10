package com.cinx.learning.lab.application;

import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.lab.application.command.SaveLabProjectCommand;
import com.cinx.learning.lab.application.query.LabProjectAuthoringView;
import com.cinx.learning.lab.application.query.LabProjectDraftView;
import com.cinx.learning.lab.application.query.LabProjectValidationView;
import com.cinx.learning.lab.application.query.LabStackView;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabGradingMode;
import com.cinx.learning.lab.domain.LabHint;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabProjectFile;
import com.cinx.learning.lab.domain.LabStack;
import com.cinx.learning.lab.domain.LabStarters;
import com.cinx.learning.shared.domain.LessonType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LabProjectAuthoringService implements ILabProjectAuthoringService {
    private final ILessonService lessonService;
    private final LabLessonRepository labs;
    private final LabStackCatalog catalog;
    private final LabProjectValidator validator;
    private final LabReleaseService releases;

    @Override
    public List<LabStackView> stacks() {
        return catalog.all().stream().map(LabProjectAuthoringService::toView).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public LabKind kindOf(String userId, String courseId, String lessonId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        return labs.findById(lessonId).map(LabLesson::getKind).orElse(null);
    }

    @Override
    @Transactional(readOnly = true)
    public LabProjectAuthoringView get(String userId, String courseId, String lessonId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        return new LabProjectAuthoringView(draftOf(project(lessonId)), releases.latestProjectCheck(lessonId), releases.history(lessonId));
    }

    @Override
    @Transactional
    public LabProjectAuthoringView create(String userId, String courseId, String lessonId, String stackId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        if (labs.findById(lessonId).isPresent()) {
            throw new AlreadyExistException("A lab already exists for lesson " + lessonId);
        }
        LabStack stack = catalog.find(stackId).orElseThrow(() -> new BadRequestException("Unknown stack " + stackId));
        List<LabProjectFile> files = new ArrayList<>();
        for (LabStack.TemplateFile t : stack.template()) {
            files.add(file(files.size(), t.path(), t.role(), t.content(), false, null, null));
        }
        LabLesson lab = LabLesson.builder()
                .lessonId(lessonId)
                .courseId(courseId)
                .kind(LabKind.PROJECT)
                .gradingMode(LabGradingMode.TESTS)
                .stackId(stack.id())
                .timeLimitMs(stack.timeLimitSec() * 1000)
                .memoryLimitMb(stack.memoryLimitMb())
                .files(files)
                .build();
        lab.setDraftHash(LabContentHash.of(lab));
        return new LabProjectAuthoringView(draftOf(labs.save(lab)), null, List.of());
    }

    @Override
    @Transactional
    public LabProjectAuthoringView save(String userId, String courseId, String lessonId, SaveLabProjectCommand command, boolean check,
                                        String expectedHash) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        LabLesson lab = project(lessonId);
        if (expectedHash != null && !expectedHash.equals(lab.getDraftHash())) {
            throw new ConflictException(ErrorCode.EDIT_CONFLICT, "The lab draft changed since you opened it");
        }
        LabStack stack = catalog.find(lab.getStackId()).orElseThrow(() -> new IllegalStateException("Stack " + lab.getStackId() + " left the catalog"));
        validator.validate(stack, lab.getStackId(), command);

        lab.setStatement(command.statement() == null ? "" : command.statement());
        lab.setEstimatedMinutes(Objects.requireNonNullElse(command.estimatedMinutes(), lab.getEstimatedMinutes()));
        lab.setPassScore(command.passScore() == null ? lab.getPassScore() : command.passScore().setScale(2, RoundingMode.HALF_UP));
        lab.setTimeLimitMs(command.timeLimitSec() == null ? lab.getTimeLimitMs() : command.timeLimitSec() * 1000);
        lab.setMemoryLimitMb(Objects.requireNonNullElse(command.memoryLimitMb(), lab.getMemoryLimitMb()));
        lab.setMaxSubmissions(command.maxSubmissions());
        lab.setFiles(files(lab, stack, command));
        lab.setHints(hints(command.hints()));
        lab.setDraftHash(LabContentHash.of(lab));
        LabLesson saved = labs.save(lab);
        if (check) {
            releases.startCheck(saved, userId);
        }
        return new LabProjectAuthoringView(draftOf(saved), releases.latestProjectCheck(lessonId), releases.history(lessonId));
    }

    @Override
    @Transactional(readOnly = true)
    public LabProjectValidationView validation(String userId, String courseId, String lessonId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        return releases.latestProjectCheck(lessonId);
    }

    private LabLesson find(String lessonId) {
        return labs.findById(lessonId).orElseThrow(() -> new NotFoundException("No lab for lesson " + lessonId));
    }

    private LabLesson project(String lessonId) {
        LabLesson lab = find(lessonId);
        if (lab.getKind() != LabKind.PROJECT) {
            throw new BadRequestException("The lab of lesson " + lessonId + " is not a project lab");
        }
        return lab;
    }

    /** The stack's own files first, exactly as the template has them; then the author's, each keeping the id its path already had */
    private List<LabProjectFile> files(LabLesson lab, LabStack stack, SaveLabProjectCommand command) {
        Map<String, String> ids = lab.getFiles().stream().collect(Collectors.toMap(LabProjectFile::getPath, LabProjectFile::getId, (a, b) -> a));
        List<LabProjectFile> result = new ArrayList<>();
        for (String path : stack.stackFiles()) {
            stack.template().stream().filter(t -> t.path().equals(path)).findFirst()
                    .ifPresent(t -> result.add(file(result.size(), path, LabFileRole.STACK, t.content(), false, null, ids.get(path))));
        }
        for (SaveLabProjectCommand.File f : command.files()) {
            if (stack.stackFiles().contains(f.path())) {
                continue;
            }
            LabFileRole role = f.role() == null ? catalog.roleFor(f.path()) : f.role();
            result.add(file(result.size(), f.path(), role, f.solution() == null ? "" : f.solution(), f.starterEdited(), f.starter(), ids.get(f.path())));
        }
        return result;
    }

    private static LabProjectFile file(int position, String path, LabFileRole role, String solution, boolean starterEdited, String starter,
                                       String id) {
        boolean editable = role == LabFileRole.EDITABLE;
        String derived = !editable ? null : starterEdited ? (starter == null ? "" : starter) : LabStarters.file(path, solution);
        return LabProjectFile.builder()
                .id(id != null ? id : UUID.randomUUID().toString())
                .path(path)
                .role(role)
                .solutionContent(solution)
                .starterContent(derived)
                .starterEdited(editable && starterEdited)
                .position(position)
                .build();
    }

    private static List<LabHint> hints(List<String> bodies) {
        List<LabHint> result = new ArrayList<>();
        for (String body : bodies) {
            if (body != null && !body.isBlank()) {
                result.add(LabHint.builder().id(UUID.randomUUID().toString()).position(result.size()).body(body.strip()).build());
            }
        }
        return result;
    }

    private static LabProjectDraftView draftOf(LabLesson lab) {
        return new LabProjectDraftView(lab.getKind(), lab.getStackId(), lab.getStatement(), lab.getEstimatedMinutes(), lab.getPassScore(),
                lab.getMaxSubmissions(), lab.getTimeLimitMs() / 1000, lab.getMemoryLimitMb(),
                lab.getHints().stream().map(LabHint::getBody).toList(),
                lab.getFiles().stream().map(f -> new LabProjectDraftView.File(f.getPath(), f.getRole(), f.getSolutionContent(),
                        f.getStarterContent(), f.isStarterEdited())).toList(),
                lab.getDraftHash(), lab.isTutorEnabled());
    }

    private static LabStackView toView(LabStack stack) {
        return new LabStackView(stack.id(), stack.label(), stack.testFramework(), stack.libraries(), stack.preview(), stack.timeLimitSec(),
                stack.memoryLimitMb(), stack.template().stream().map(t -> new LabProjectDraftView.File(t.path(), t.role(), t.content(),
                        t.role() == LabFileRole.EDITABLE ? LabStarters.file(t.path(), t.content()) : null, false)).toList());
    }
}
