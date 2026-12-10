package com.cinx.learning.lab.application;

import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.lab.application.command.CreateLabCommand;
import com.cinx.learning.lab.application.command.SaveLabDraftCommand;
import com.cinx.learning.lab.application.mapper.LabDraftViewMapper;
import com.cinx.learning.lab.application.query.LabAuthoringView;
import com.cinx.learning.lab.application.query.LabDraftView;
import com.cinx.learning.lab.application.query.LabRuntimeView;
import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabHint;
import com.cinx.learning.lab.domain.LabLanguage;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabStarters;
import com.cinx.learning.lab.domain.LabTestCase;
import com.cinx.learning.shared.domain.LessonType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LabAuthoringService implements ILabAuthoringService {
    private final ILessonService lessonService;
    private final LabLessonRepository labs;
    private final LabRuntimeCatalog catalog;
    private final LabDraftValidator validator;
    private final LabDraftViewMapper views;
    private final LabReleaseService releases;

    @Override
    public List<LabRuntimeView> runtimes() {
        return catalog.all().stream().map(views::toView).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public LabAuthoringView get(String userId, String courseId, String lessonId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        return new LabAuthoringView(views.toView(find(lessonId)), releases.latestCheck(lessonId), releases.history(lessonId));
    }

    @Override
    @Transactional
    public LabAuthoringView create(String userId, String courseId, String lessonId, CreateLabCommand command) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        if (labs.findById(lessonId).isPresent()) {
            throw new AlreadyExistException("A lab already exists for lesson " + lessonId);
        }
        LabMode mode = command == null || command.mode() == null ? LabMode.FUNCTION : command.mode();
        LabLesson lab = LabLesson.builder()
                .lessonId(lessonId)
                .courseId(courseId)
                .mode(mode)
                .comparator(comparatorFor(mode, null))
                .build();
        lab.setDraftHash(LabContentHash.of(lab));
        return new LabAuthoringView(views.toView(labs.save(lab)), null, List.of());
    }

    @Override
    @Transactional
    public LabAuthoringView save(String userId, String courseId, String lessonId, SaveLabDraftCommand command, boolean check) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        LabLesson lab = find(lessonId);
        validator.validate(command);

        LabMode mode = command.mode() == null ? LabMode.FUNCTION : command.mode();
        boolean sameShape = mode == lab.getMode() && Objects.equals(command.signature(), lab.getSignature());
        lab.setMode(mode);
        lab.setSignature(mode == LabMode.FUNCTION ? command.signature() : null);
        lab.setStatement(command.statement() == null ? "" : command.statement());
        // a field the request leaves out keeps its stored value
        lab.setEstimatedMinutes(Objects.requireNonNullElse(command.estimatedMinutes(), lab.getEstimatedMinutes()));
        lab.setPassScore(command.passScore() == null ? lab.getPassScore() : command.passScore().setScale(2, RoundingMode.HALF_UP));
        lab.setTimeLimitMs(Objects.requireNonNullElse(command.timeLimitMs(), lab.getTimeLimitMs()));
        lab.setMemoryLimitMb(Objects.requireNonNullElse(command.memoryLimitMb(), lab.getMemoryLimitMb()));
        lab.setComparator(comparatorFor(mode, command.comparator()));
        lab.setMaxSubmissions(command.maxSubmissions());
        lab.setLanguages(languages(lab, command));
        lab.setReferenceRuntimeId(referenceOf(command.referenceRuntimeId(), lab.getLanguages()));
        lab.setTestCases(cases(lab, command, sameShape));
        lab.setHints(hints(command.hints()));
        lab.setDraftHash(LabContentHash.of(lab));
        LabLesson saved = labs.save(lab);
        var validation = check ? releases.startCheck(saved, userId) : releases.latestCheck(lessonId);
        return new LabAuthoringView(views.toView(saved), validation, releases.history(lessonId));
    }

    @Override
    @Transactional
    public void setTutorEnabled(String userId, String courseId, String lessonId, boolean enabled) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        LabLesson lab = find(lessonId);
        if (lab.isTutorEnabled() != enabled) {
            lab.setTutorEnabled(enabled);
            labs.save(lab);
        }
    }

    private LabLesson find(String lessonId) {
        return labs.findById(lessonId).orElseThrow(() -> new NotFoundException("No lab for lesson " + lessonId));
    }

    /** FUNCTION compares returned values; PROGRAM compares stdout and falls back to tokens. */
    static LabComparator comparatorFor(LabMode mode, LabComparator asked) {
        if (mode == LabMode.FUNCTION) {
            return LabComparator.VALUE;
        }
        return asked == null || asked == LabComparator.VALUE ? LabComparator.TOKENS : asked;
    }

    private List<LabLanguage> languages(LabLesson lab, SaveLabDraftCommand command) {
        List<LabLanguage> result = new ArrayList<>();
        for (SaveLabDraftCommand.Language l : command.languages()) {
            var runtime = catalog.find(l.runtimeId()).orElseThrow();
            String solution = l.solutionCode() == null || l.solutionCode().isBlank() ? null : l.solutionCode();
            String starter;
            if (l.starterEdited()) {
                starter = l.starterCode() == null ? "" : l.starterCode();
            } else if (lab.getMode() == LabMode.FUNCTION) {
                starter = LabStarters.function(lab.getSignature(), runtime);
            } else if (solution != null) {
                starter = LabStarters.program(solution, runtime);
            } else {
                starter = l.starterCode() == null ? "" : l.starterCode();
            }
            result.add(LabLanguage.builder()
                    .runtimeId(l.runtimeId())
                    .starterCode(starter)
                    .starterEdited(l.starterEdited())
                    .solutionCode(solution)
                    .position(result.size())
                    .build());
        }
        return result;
    }

    /** The asked reference when it has a solution, else the first language with one, else none */
    private static String referenceOf(String asked, List<LabLanguage> languages) {
        List<String> withSolution = languages.stream().filter(l -> l.getSolutionCode() != null).map(LabLanguage::getRuntimeId).toList();
        if (asked != null && withSolution.contains(asked)) {
            return asked;
        }
        return withSolution.isEmpty() ? null : withSolution.get(0);
    }

    /**
     * A case keeps its id only when it already belongs to this lab (ids are global keys). An unlocked expected output
     * is the reference solution's, so it survives only while the input and the signature are unchanged.
     */
    private static List<LabTestCase> cases(LabLesson lab, SaveLabDraftCommand command, boolean sameShape) {
        Map<String, LabTestCase> stored = lab.getTestCases().stream()
                .collect(Collectors.toMap(LabTestCase::getId, Function.identity(), (a, b) -> a));
        List<LabTestCase> result = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (SaveLabDraftCommand.TestCase c : command.cases()) {
            LabTestCase before = c.id() != null && used.add(c.id()) ? stored.get(c.id()) : null;
            String expected;
            if (c.expectedLocked()) {
                expected = c.expected();
            } else if (before != null && sameShape && Objects.equals(before.getInput(), c.input())) {
                expected = before.getExpected();
            } else {
                expected = null;
            }
            result.add(LabTestCase.builder()
                    .id(before != null ? before.getId() : UUID.randomUUID().toString())
                    .position(result.size())
                    .name(c.name() == null || c.name().isBlank() ? null : c.name().strip())
                    .input(c.input())
                    .expected(expected)
                    .expectedLocked(c.expectedLocked())
                    .visible(c.visible())
                    .weight(c.weight() == null ? 1 : c.weight())
                    .build());
        }
        return result;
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
}
