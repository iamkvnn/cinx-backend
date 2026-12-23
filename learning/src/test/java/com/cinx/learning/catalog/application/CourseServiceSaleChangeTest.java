package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.UpdateCourseCommand;
import com.cinx.learning.catalog.domain.CategoryRepository;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseDraft;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.shared.domain.CourseStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Who may change the price or the certificate: only a save that really changes one asks for that right. */
@ExtendWith(MockitoExtension.class)
class CourseServiceSaleChangeTest {
    @Mock
    private CourseRepository courseRepository;
    @Mock
    private CategoryRepository categoryRepository;
    @Mock
    private ICourseDraftService courseDraftService;
    @Mock
    private ICourseAccessService courseAccessService;
    @InjectMocks
    private CourseService service;

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private static Course course() {
        return Course.builder().status(CourseStatus.PUBLISHED).price(HUNDRED).hasCertificate(true)
                .certificateTitle("Java").build();
    }

    private static UpdateCourseCommand save(BigDecimal price, BigDecimal discounted, Boolean certificate, String title) {
        return new UpdateCourseCommand("t", "d", "cat", price, discounted, null, null, certificate, title, null, null);
    }

    private void existing(Course course, CourseDraft draft) {
        when(courseRepository.findById("c1")).thenReturn(Optional.of(course));
        when(courseDraftService.findDraft(course)).thenReturn(Optional.ofNullable(draft));
    }

    private void assertAsksForTheRight(UpdateCourseCommand command, CourseDraft draft) {
        Course course = course();
        existing(course, draft);
        doThrow(new SecurityException("sale")).when(courseAccessService).ensureCanChangeSale("u1", course);
        assertThatThrownBy(() -> service.updateCourse("u1", "c1", command)).isInstanceOf(SecurityException.class);
    }

    @Test
    void aNewPriceDiscountCertificateOrTitleIsASaleChange() {
        for (UpdateCourseCommand command : List.of(save(BigDecimal.TEN, null, null, null), save(HUNDRED, BigDecimal.TEN, null, null),
                save(HUNDRED, null, false, null), save(null, null, null, "Python"))) {
            assertAsksForTheRight(command, null);
        }
    }

    @Test
    void theDraftTheEditorSawIsWhatASaveIsComparedWith() {
        CourseDraft draft = CourseDraft.builder().price(BigDecimal.TEN).discountedPrice(BigDecimal.ONE)
                .hasCertificate(false).certificateTitle("Draft").build();
        assertAsksForTheRight(save(HUNDRED, BigDecimal.ONE, false, "Draft"), draft);
    }

    @Test
    void sendingTheSameFormBackAsksForNoExtraRight() {
        Course course = course();
        existing(course, null);
        when(categoryRepository.findById("cat")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateCourse("u1", "c1", save(new BigDecimal("100.00"), null, true, "Java")))
                .isInstanceOf(RuntimeException.class);

        verify(courseAccessService, never()).ensureCanChangeSale("u1", course);
    }
}
