package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LabLookupService implements LabLookup {
    private final LabLessonRepository labs;

    @Override
    @Transactional(readOnly = true)
    public Set<String> released(Collection<String> lessonIds) {
        return labs.findAllByIds(lessonIds).stream()
                .filter(lab -> lab.getCurrentReleaseId() != null)
                .map(LabLesson::getLessonId)
                .collect(Collectors.toSet());
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Integer> estimatedMinutes(Collection<String> lessonIds) {
        return labs.findAllByIds(lessonIds).stream()
                .collect(Collectors.toMap(LabLesson::getLessonId, LabLesson::getEstimatedMinutes, (a, b) -> a));
    }
}
