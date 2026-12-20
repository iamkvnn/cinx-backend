package com.cinx.learning.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.cinx.common.paging.PageQuery;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.shared.domain.CourseStatus;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The public listing returns only published courses, and each filter narrows it (the rule lives in the JPQL). */
class CourseListingIT extends AbstractMySqlContainerTest {
    @Autowired CourseRepository courses;

    @Test
    @Tag("TC-COM-01-02.2")
    void theListingKeepsOnlyPublishedCoursesAndEachFilterNarrowsIt() {
        String token = "listing-" + UUID.randomUUID();
        Course published = courses.save(course(token + " published", CourseStatus.PUBLISHED, "100000", 30L, true));
        Course draft = courses.save(course(token + " draft", CourseStatus.DRAFT, "100000", 30L, true));
        Course pricey = courses.save(course(token + " pricey", CourseStatus.PUBLISHED, "500000", 120L, false));

        assertThat(ids(token, null, null, null, null)).containsExactlyInAnyOrder(published.getId(), pricey.getId())
                .doesNotContain(draft.getId());
        assertThat(ids(token, new BigDecimal("200000"), null, null, null)).containsExactly(published.getId());
        assertThat(ids(token, null, false, null, null)).containsExactly(pricey.getId());
        assertThat(ids(token, null, null, 60L, null)).containsExactly(pricey.getId());
        assertThat(ids(token, null, null, null, 60L)).containsExactly(published.getId());
    }

    private List<String> ids(String token, BigDecimal priceTo, Boolean hasCertificate, Long durationFrom, Long durationTo) {
        return courses.searchPublished(token, null, null, null, null, priceTo, hasCertificate, null, durationFrom, durationTo,
                        new PageQuery(1, 10, null))
                .content().stream().map(Course::getId).toList();
    }

    private static Course course(String title, CourseStatus status, String price, Long duration, boolean hasCertificate) {
        Course course = new Course();
        course.setTitle(title);
        course.setDescription(title);
        course.setStatus(status);
        course.setPrice(new BigDecimal(price));
        course.setDuration(duration);
        course.setHasCertificate(hasCertificate);
        course.setInstructorId("instructor-" + UUID.randomUUID());
        return course;
    }
}
