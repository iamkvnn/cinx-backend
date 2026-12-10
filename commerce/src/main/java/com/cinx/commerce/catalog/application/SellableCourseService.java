package com.cinx.commerce.catalog.application;

import com.cinx.commerce.catalog.application.query.SellableCourseView;
import com.cinx.commerce.catalog.domain.SellableCourseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class SellableCourseService implements SellableCourses {
    private final SellableCourseRepository courses;

    @Override
    @Transactional(readOnly = true)
    public Optional<SellableCourseView> findById(String courseId) {
        return courses.findById(courseId).map(SellableCourseView::of);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, SellableCourseView> findAllByIds(Collection<String> courseIds) {
        if (courseIds.isEmpty()) return Map.of();
        return courses.findAllByIds(courseIds).stream().map(SellableCourseView::of)
                .collect(Collectors.toMap(SellableCourseView::courseId, Function.identity()));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SellableCourseView> findSellable(String courseId) {
        return findById(courseId).filter(SellableCourseView::sellable);
    }
}
