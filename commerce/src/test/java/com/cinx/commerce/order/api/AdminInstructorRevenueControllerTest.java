package com.cinx.commerce.order.api;

import com.cinx.commerce.order.api.mapper.InstructorRevenueMapper;
import com.cinx.commerce.order.application.IInstructorRevenueService;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AdminInstructorRevenueControllerTest {
    private final IInstructorRevenueService service = mock(IInstructorRevenueService.class);
    private final InstructorRevenueMapper mapper = mock(InstructorRevenueMapper.class);
    private final AdminInstructorRevenueController controller = new AdminInstructorRevenueController(service, mapper);

    @Test
    void readsTheInstructorNamedInThePathNotTheCaller() throws Exception {
        LocalDate from = LocalDate.of(2026, 1, 1);
        LocalDate to = LocalDate.of(2026, 12, 31);

        controller.revenue("instructor-7", from, to, "course-3");

        verify(service).revenue("instructor-7", from, to, "course-3");
    }

    @Test
    void isLimitedToAdminsWhoMayReadAnyOrder() throws Exception {
        PreAuthorize guard = AdminInstructorRevenueController.class
                .getDeclaredMethod("revenue", String.class, LocalDate.class, LocalDate.class, String.class)
                .getAnnotation(PreAuthorize.class);

        assertThat(guard.value()).isEqualTo("hasAuthority('PERM_commerce.order.read.any')");
    }
}
