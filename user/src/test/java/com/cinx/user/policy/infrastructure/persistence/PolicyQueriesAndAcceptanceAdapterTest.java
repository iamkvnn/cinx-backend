package com.cinx.user.policy.infrastructure.persistence;

import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.user.policy.application.query.PolicySummaryView;
import com.cinx.user.policy.domain.PolicyAcceptance;
import com.cinx.user.policy.domain.PolicyStatus;
import com.cinx.user.policy.domain.PolicyType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PolicyQueriesAndAcceptanceAdapterTest {
    @Mock PolicyDocumentJpaRepository documents;
    @Mock PolicyAcceptanceJpaRepository acceptances;
    private final LocalDateTime t = LocalDateTime.of(2026, 6, 7, 8, 9);

    private PolicyDocumentJpaEntity doc(String id, PolicyStatus status) {
        PolicyDocumentJpaEntity e = new PolicyDocumentJpaEntity();
        e.setId(id);
        e.setPolicyType(PolicyType.TERMS);
        e.setSlug("terms");
        e.setTitle("Terms " + id);
        e.setStatus(status);
        e.setVersionNumber(2);
        e.setPublishedAt(t);
        e.setDisplayOrder(1);
        return e;
    }

    @Test
    void publishedSummariesComeFromThePublishedQueryOnly() {
        when(documents.findAllByStatusOrderByDisplayOrderAscPublishedAtDesc(PolicyStatus.PUBLISHED))
                .thenReturn(List.of(doc("d1", PolicyStatus.PUBLISHED), doc("d2", PolicyStatus.PUBLISHED)));

        List<PolicySummaryView> views = new PolicyQueriesAdapter(documents).findPublishedSummaries();

        assertThat(views).extracting(PolicySummaryView::id).containsExactly("d1", "d2");
        assertThat(views.get(0).publishedAt()).isEqualTo(t);
        assertThat(views.get(0).versionNumber()).isEqualTo(2);
    }

    @Test
    void managementListIsPagedFromOneAndKeepsTheTotal() {
        when(documents.findAllForManagement(eq(PolicyStatus.DRAFT), eq(PolicyType.TERMS), eq("te"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(doc("d1", PolicyStatus.DRAFT)), org.springframework.data.domain.PageRequest.of(2, 3), 7));

        PageResult<PolicySummaryView> result = new PolicyQueriesAdapter(documents)
                .findAllForManagement(PolicyStatus.DRAFT, PolicyType.TERMS, "te", new PageQuery(3, 3, null));

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(documents).findAllForManagement(any(), any(), any(), pageable.capture());
        assertThat(pageable.getValue().getPageNumber()).isEqualTo(2);
        assertThat(result.totalElements()).isEqualTo(7);
        assertThat(result.page()).isEqualTo(3);
        assertThat(result.content()).extracting(PolicySummaryView::status).containsExactly(PolicyStatus.DRAFT);
    }

    @Test
    void acceptancesAreStoredWithThePolicyVersionTheLearnerSaw() {
        when(acceptances.saveAll(any())).thenAnswer(i -> {
            List<PolicyAcceptanceJpaEntity> rows = i.getArgument(0);
            for (int n = 0; n < rows.size(); n++) rows.get(n).setId("a" + n);
            return rows;
        });

        List<PolicyAcceptance> saved = new PolicyAcceptanceRepositoryAdapter(acceptances).saveAll(List.of(
                PolicyAcceptance.builder().userId("u1").policyId("p1").policyVersion(3).acceptedAt(t).build(),
                PolicyAcceptance.builder().userId("u1").policyId("p2").policyVersion(1).acceptedAt(t).build()));

        assertThat(saved).extracting(PolicyAcceptance::getId).containsExactly("a0", "a1");
        assertThat(saved).extracting(PolicyAcceptance::getPolicyVersion).containsExactly(3, 1);
        assertThat(saved).extracting(PolicyAcceptance::getPolicyId).containsExactly("p1", "p2");
        assertThat(saved.get(0).getAcceptedAt()).isEqualTo(t);
    }
}
