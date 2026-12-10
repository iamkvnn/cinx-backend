package com.cinx.user.policy.api.mapper;

import com.cinx.user.policy.api.dto.request.CreatePolicyRequest;
import com.cinx.user.policy.api.dto.request.PolicySectionRequest;
import com.cinx.user.policy.api.dto.request.UpdatePolicyRequest;
import com.cinx.user.policy.api.dto.response.PolicyDetailResponse;
import com.cinx.user.policy.api.dto.response.PolicySectionResponse;
import com.cinx.user.policy.api.dto.response.PolicySummaryResponse;
import com.cinx.user.policy.application.command.CreatePolicyCommand;
import com.cinx.user.policy.application.command.PolicySectionCommand;
import com.cinx.user.policy.application.command.UpdatePolicyCommand;
import com.cinx.user.policy.application.query.PolicySectionView;
import com.cinx.user.policy.application.query.PolicySummaryView;
import com.cinx.user.policy.application.query.PolicyView;
import com.cinx.user.policy.domain.PolicyStatus;
import com.cinx.user.policy.domain.PolicyType;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyMapperTest {
    private final PolicyMapper mapper = new PolicyMapperImpl();
    private final LocalDateTime t = LocalDateTime.of(2026, 5, 6, 7, 8);

    @Test
    void summaryViewBecomesSummaryResponse() {
        PolicySummaryResponse r = mapper.toSummaryResponse(new PolicySummaryView("d1", PolicyType.PRIVACY, "privacy", "Privacy",
                "sum", PolicyStatus.PUBLISHED, 3, t, t.plusDays(1), 2));

        assertThat(r).isEqualTo(new PolicySummaryResponse("d1", PolicyType.PRIVACY, "privacy", "Privacy", "sum",
                PolicyStatus.PUBLISHED, 3, t, t.plusDays(1), 2));
    }

    @Test
    void detailViewKeepsSectionOrderAndNullsMapToNull() {
        PolicyView view = new PolicyView("d1", PolicyType.TERMS, "terms", "Terms", null, PolicyStatus.DRAFT, 1, null, null, 1,
                List.of(new PolicySectionView("s1", "H1", "h1", "B1", 1), new PolicySectionView("s2", "H2", "h2", "B2", 2)));

        PolicyDetailResponse r = mapper.toDetailResponse(view);

        assertThat(r.status()).isEqualTo(PolicyStatus.DRAFT);
        assertThat(r.publishedAt()).isNull();
        assertThat(r.sections()).extracting(PolicySectionResponse::heading).containsExactly("H1", "H2");
        assertThat(mapper.toDetailResponse(null)).isNull();
        assertThat(mapper.toSummaryResponse(null)).isNull();
        assertThat(mapper.toSectionResponse(null)).isNull();
        assertThat(mapper.toDetailResponse(new PolicyView("d", PolicyType.TERMS, "t", "T", null, PolicyStatus.DRAFT, 1, null, null, 1, null)).sections()).isNull();
    }

    @Test
    void sectionViewBecomesSectionResponse() {
        assertThat(mapper.toSectionResponse(new PolicySectionView("s1", "H", "h", "B", 4)))
                .isEqualTo(new PolicySectionResponse("s1", "H", "h", "B", 4));
    }

    @Test
    void createRequestBecomesCommandWithItsSections() {
        CreatePolicyCommand c = mapper.toCommand(new CreatePolicyRequest(PolicyType.TERMS, "terms", "Terms", "s", t, 5,
                List.of(new PolicySectionRequest("H", "h", "B", 1))));

        assertThat(c.policyType()).isEqualTo(PolicyType.TERMS);
        assertThat(c.slug()).isEqualTo("terms");
        assertThat(c.displayOrder()).isEqualTo(5);
        assertThat(c.sections()).containsExactly(new PolicySectionCommand("H", "h", "B", 1));
        assertThat(mapper.toCommand((CreatePolicyRequest) null)).isNull();
    }

    @Test
    void updateRequestMayLeaveTheTypeNullToKeepIt() {
        UpdatePolicyCommand c = mapper.toCommand(new UpdatePolicyRequest(null, "New", null, null, null,
                List.of(new PolicySectionRequest("H", null, "B", 1))));

        assertThat(c.policyType()).isNull();
        assertThat(c.title()).isEqualTo("New");
        assertThat(c.sections()).containsExactly(new PolicySectionCommand("H", null, "B", 1));
        assertThat(mapper.toCommand((UpdatePolicyRequest) null)).isNull();
        assertThat(mapper.toCommand((PolicySectionRequest) null)).isNull();
        assertThat(mapper.toCommand(new UpdatePolicyRequest(null, "N", null, null, null, null)).sections()).isNull();
    }
}
