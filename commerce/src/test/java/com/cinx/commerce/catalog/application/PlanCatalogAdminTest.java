package com.cinx.commerce.catalog.application;

import com.cinx.commerce.catalog.application.command.CreatePlanDraftCommand;
import com.cinx.commerce.catalog.application.query.PublishedPlanView;
import com.cinx.commerce.catalog.domain.BillingPolicyVersion;
import com.cinx.commerce.catalog.domain.CommerceFeatureRegistry;
import com.cinx.commerce.catalog.domain.PlanCatalogRepository;
import com.cinx.commerce.catalog.domain.PlanEntitlement;
import com.cinx.commerce.catalog.domain.PlanOffer;
import com.cinx.commerce.catalog.domain.PlanPrice;
import com.cinx.commerce.catalog.domain.PlanProductLine;
import com.cinx.commerce.catalog.domain.SubscriptionPlan;
import com.cinx.commerce.catalog.domain.SubscriptionPlanVersion;
import com.cinx.commerce.subscription.application.BillingAvailability;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The plan lifecycle an admin drives: draft, validate, publish, retire, and every rule that stops a bad version going live. */
@ExtendWith(MockitoExtension.class)
class PlanCatalogAdminTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);

    @Mock private PlanCatalogRepository catalog;
    @Mock private BillingAvailability billing;
    private PlanCatalogService service;
    private SubscriptionPlan plan;
    private SubscriptionPlanVersion version;

    @BeforeEach
    void setUp() {
        service = new PlanCatalogService(catalog, billing, CLOCK);
        plan = SubscriptionPlan.builder().id("p1").code("PLUS").productLineId("l1").lifecycleStatus("DRAFT").build();
        version = SubscriptionPlanVersion.builder().id("v1").planId("p1").versionNumber(2).publicationStatus("DRAFT")
                .billingPolicyVersionId("bp").defaultLocale("vi-VN").build();
        lenient().when(catalog.findPlanByCode("PLUS")).thenReturn(Optional.of(plan));
        lenient().when(catalog.findVersion("p1", 2)).thenReturn(Optional.of(version));
        lenient().when(catalog.findPlanById("p1")).thenReturn(Optional.of(plan));
        lenient().when(catalog.findProductLineById("l1")).thenReturn(Optional.of(PlanProductLine.builder().id("l1").code("LEARNING").build()));
        lenient().when(catalog.findEntitlements("v1")).thenReturn(List.of());
        lenient().when(catalog.saveVersion(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(catalog.savePlan(any())).thenAnswer(i -> i.getArgument(0));
    }

    private PlanOffer offer(String priceId) {
        return PlanOffer.builder().id("o1").planId("p1").planVersionId("v1").priceId(priceId).marketCode("VN").status("ACTIVE").build();
    }

    private PlanPrice reconciledPrice() {
        return PlanPrice.builder().id("pr1").planId("p1").marketCode("VN").currency("VND").amount(new BigDecimal("99000"))
                .status("RECONCILED").providerPriceRef("price_x").billingInterval("MONTH").intervalCount(1).build();
    }

    @Test
    void createDraft_buildsLineAndPlanAndNumbersTheVersionAfterTheLatest() {
        PlanProductLine line = PlanProductLine.builder().id("l1").code("LEARNING").build();
        when(catalog.findProductLineByCode("LEARNING")).thenReturn(Optional.of(line));
        when(catalog.findBillingPolicy("STANDARD_NO_TRIAL", 1)).thenReturn(Optional.of(BillingPolicyVersion.builder().id("bp").build()));
        when(catalog.findVersionsOfPlan("p1")).thenReturn(List.of(version, SubscriptionPlanVersion.builder().versionNumber(1).build()));
        when(catalog.findPlanById("p1")).thenReturn(Optional.of(plan));

        PublishedPlanView view = service.createDraft(new CreatePlanDraftCommand("PLUS", "LEARNING", null));

        assertThat(view.version()).isEqualTo(3);
        assertThat(view.defaultLocale()).isEqualTo("vi-VN");
        assertThat(view.productLine()).isEqualTo("LEARNING");
    }

    @Test
    void createDraft_createsMissingLinePlanAndPolicyAndKeepsTheRequestedLocale() {
        when(catalog.findProductLineByCode("NEW")).thenReturn(Optional.empty());
        when(catalog.saveProductLine(any())).thenAnswer(i -> i.getArgument(0));
        when(catalog.findPlanByCode("NEWPLAN")).thenReturn(Optional.empty());
        when(catalog.findBillingPolicy("STANDARD_NO_TRIAL", 1)).thenReturn(Optional.empty());
        when(catalog.saveBillingPolicy(any())).thenAnswer(i -> i.getArgument(0));
        when(catalog.findVersionsOfPlan(any())).thenReturn(List.of());
        when(catalog.findPlanById(any())).thenAnswer(i -> Optional.of(SubscriptionPlan.builder().id(i.getArgument(0)).code("NEWPLAN").productLineId("l-new").build()));
        when(catalog.findProductLineById(any())).thenReturn(Optional.of(PlanProductLine.builder().code("NEW").build()));

        PublishedPlanView view = service.createDraft(new CreatePlanDraftCommand("NEWPLAN", "NEW", "en-US"));

        assertThat(view.version()).isEqualTo(1);
        assertThat(view.defaultLocale()).isEqualTo("en-US");
        verify(catalog).saveBillingPolicy(any());
    }

    @Test
    void createDraft_rejectsAPlanCodeOwnedByAnotherProductLine() {
        when(catalog.findProductLineByCode("OTHER")).thenReturn(Optional.of(PlanProductLine.builder().id("l2").code("OTHER").build()));

        assertThatThrownBy(() -> service.createDraft(new CreatePlanDraftCommand("PLUS", "OTHER", null)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("another product line");
        verify(catalog, never()).saveVersion(any());
    }

    @Test
    void publish_rejectsAVersionThatIsNotADraft() {
        version.setPublicationStatus("PUBLISHED");

        assertThatThrownBy(() -> service.publish("PLUS", 2, "admin")).isInstanceOf(ConflictException.class);
    }

    @Test
    void publish_unknownPlanOrVersionIsNotFound() {
        assertThatThrownBy(() -> service.publish("NOPE", 2, "admin")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.publish("PLUS", 9, "admin")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void publish_requiresAnActiveOffer() {
        when(catalog.findOffers("v1", "ACTIVE")).thenReturn(List.of());

        assertThatThrownBy(() -> service.publish("PLUS", 2, "admin"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("active offer");
        assertThat(version.getPublicationStatus()).isEqualTo("DRAFT");
    }

    @Test
    void publish_freeOfferGoesLiveAndActivatesThePlan() {
        when(catalog.findOffers("v1", "ACTIVE")).thenReturn(List.of(offer(null)));

        service.publish("PLUS", 2, "admin");

        assertThat(version.getPublicationStatus()).isEqualTo("PUBLISHED");
        assertThat(version.getPublishedBy()).isEqualTo("admin");
        assertThat(version.getPublishedAt()).isEqualTo(LocalDateTime.of(2026, 12, 1, 0, 0));
        assertThat(plan.getLifecycleStatus()).isEqualTo("ACTIVE");
    }

    @Test
    void publish_paidOfferNeedsAReconciledProviderReference() {
        PlanPrice price = reconciledPrice();
        price.setStatus("DRAFT");
        when(catalog.findOffers("v1", "ACTIVE")).thenReturn(List.of(offer("pr1")));
        when(catalog.findPrice("pr1", "p1")).thenReturn(Optional.of(price));

        assertThatThrownBy(() -> service.publish("PLUS", 2, "admin"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("not reconciled");
    }

    @Test
    void publish_paidOfferWithAReconciledPriceSucceeds() {
        when(catalog.findOffers("v1", "ACTIVE")).thenReturn(List.of(offer("pr1")));
        when(catalog.findPrice("pr1", "p1")).thenReturn(Optional.of(reconciledPrice()));

        service.publish("PLUS", 2, "admin");

        assertThat(version.getPublicationStatus()).isEqualTo("PUBLISHED");
    }

    @Test
    void validate_rejectsAnOfferWhoseMarketDiffersFromItsPrice() {
        PlanPrice price = reconciledPrice();
        price.setMarketCode("US");
        when(catalog.findOffers("v1", "ACTIVE")).thenReturn(List.of(offer("pr1")));
        when(catalog.findPrice("pr1", "p1")).thenReturn(Optional.of(price));

        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("market");
    }

    @Test
    void validate_rejectsNegativeAndMissingAmountsAndForeignPrices() {
        PlanPrice price = reconciledPrice();
        when(catalog.findOffers("v1", "ACTIVE")).thenReturn(List.of(offer("pr1")));
        when(catalog.findPrice("pr1", "p1")).thenReturn(Optional.of(price));

        price.setAmount(new BigDecimal("-1"));
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("non-negative");
        price.setAmount(null);
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("non-negative");

        when(catalog.findPrice("pr1", "p1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("does not belong to the plan");
    }

    @Test
    void validate_vndAmountWithDecimalsIsRejected() {
        PlanPrice price = reconciledPrice();
        price.setAmount(new BigDecimal("99000.5"));
        when(catalog.findOffers("v1", "ACTIVE")).thenReturn(List.of(offer("pr1")));
        when(catalog.findPrice("pr1", "p1")).thenReturn(Optional.of(price));

        assertThatThrownBy(() -> service.validate("PLUS", 2)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void validate_rejectsInvertedSalesWindowAndForeignOffer() {
        PlanOffer windowed = offer(null);
        windowed.setSalesStart(LocalDateTime.of(2026, 12, 2, 0, 0));
        windowed.setSalesEnd(LocalDateTime.of(2026, 12, 1, 0, 0));
        when(catalog.findOffers("v1", "ACTIVE")).thenReturn(List.of(windowed));
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("sales_start");

        PlanOffer foreign = offer(null);
        foreign.setPlanId("other");
        when(catalog.findOffers("v1", "ACTIVE")).thenReturn(List.of(foreign));
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("does not belong");
    }

    @Test
    void validate_rejectsAVersionWithoutPolicyOrLocale() {
        version.setBillingPolicyVersionId(null);
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("billing policy or locale");
        version.setBillingPolicyVersionId("bp");
        version.setDefaultLocale(" ");
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("billing policy or locale");
    }

    private void withGrant(PlanEntitlement entitlement, CommerceFeatureRegistry feature) {
        when(catalog.findOffers("v1", "ACTIVE")).thenReturn(List.of(offer(null)));
        when(catalog.findEntitlements("v1")).thenReturn(List.of(entitlement));
        lenient().when(catalog.findFeature(entitlement.getFeatureKey())).thenReturn(Optional.ofNullable(feature));
    }

    private CommerceFeatureRegistry feature(String type) {
        return CommerceFeatureRegistry.builder().featureKey("f").valueType(type).unit("COUNT").resetPolicies("MONTHLY, DAILY")
                .saleable(true).active(true).build();
    }

    @Test
    void validate_unknownFeatureAndUnknownGrantTypeAreRejected() {
        withGrant(PlanEntitlement.builder().featureKey("f").grantType("BOOLEAN").booleanValue(true).build(), null);
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("unknown feature");

        when(catalog.findFeature("f")).thenReturn(Optional.of(feature("BOOLEAN")));
        when(catalog.findEntitlements("v1")).thenReturn(List.of(PlanEntitlement.builder().featureKey("f").grantType("WEIRD").build()));
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("grant type");
    }

    @Test
    void validate_booleanGrantMayNotCarryQuotaFields() {
        withGrant(PlanEntitlement.builder().featureKey("f").grantType("BOOLEAN").booleanValue(true).quotaLimit(5L).build(), feature("BOOLEAN"));

        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("BOOLEAN feature grants");
    }

    @Test
    void validate_quotaGrantNeedsUnitResetPolicyAndExactlyOneLimitMode() {
        withGrant(PlanEntitlement.builder().featureKey("f").grantType("QUOTA").quotaLimit(5L).build(), feature("QUOTA"));
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("QUOTA feature grants");

        when(catalog.findEntitlements("v1")).thenReturn(List.of(PlanEntitlement.builder().featureKey("f").grantType("QUOTA")
                .quotaUnit("COUNT").resetPolicy("MONTHLY").quotaUnlimited(true).quotaLimit(5L).build()));
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("QUOTA feature grants");

        when(catalog.findEntitlements("v1")).thenReturn(List.of(PlanEntitlement.builder().featureKey("f").grantType("QUOTA")
                .quotaUnit("COUNT").resetPolicy("MONTHLY").quotaLimit(-1L).build()));
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("QUOTA feature grants");
    }

    @Test
    void validate_limitGrantMayNotCarryUnitOrSwitch() {
        withGrant(PlanEntitlement.builder().featureKey("f").grantType("LIMIT").quotaLimit(3L).quotaUnit("COUNT").build(), feature("LIMIT"));

        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("LIMIT feature grants");
    }

    @Test
    void validate_grantMetadataMustMatchTheRegistry() {
        PlanEntitlement quota = PlanEntitlement.builder().featureKey("f").grantType("QUOTA").quotaLimit(5L)
                .quotaUnit("COUNT").resetPolicy("YEARLY").build();
        withGrant(quota, feature("QUOTA"));
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("does not match the registry");

        quota.setResetPolicy("daily");
        quota.setQuotaUnit("MINUTES");
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("does not match the registry");

        when(catalog.findEntitlements("v1")).thenReturn(List.of(PlanEntitlement.builder().featureKey("f").grantType("BOOLEAN").booleanValue(true).build()));
        when(catalog.findFeature("f")).thenReturn(Optional.of(feature("LIMIT")));
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("does not match the registry");
    }

    @Test
    void validate_grantingADisabledFeatureIsRejectedButAZeroGrantIsAllowed() {
        CommerceFeatureRegistry off = feature("BOOLEAN");
        off.setSaleable(false);
        withGrant(PlanEntitlement.builder().featureKey("f").grantType("BOOLEAN").booleanValue(true).build(), off);
        assertThatThrownBy(() -> service.validate("PLUS", 2)).hasMessageContaining("non-saleable");

        when(catalog.findEntitlements("v1")).thenReturn(List.of(PlanEntitlement.builder().featureKey("f").grantType("BOOLEAN").booleanValue(false).build()));
        assertThat(service.validate("PLUS", 2).code()).isEqualTo("PLUS");
    }

    @Test
    void validate_validQuotaGrantPasses() {
        withGrant(PlanEntitlement.builder().featureKey("f").grantType("QUOTA").quotaLimit(5L).quotaUnit("count").resetPolicy("daily").build(),
                feature("QUOTA"));
        when(catalog.findFeatures(any())).thenReturn(List.of(feature("QUOTA")));

        PublishedPlanView view = service.validate("PLUS", 2);

        assertThat(view.features()).hasSize(1);
        assertThat(view.features().get(0).enabled()).isTrue();
    }

    @Test
    void retire_marksTheVersionAndRetiresAnActivePlan() {
        plan.setLifecycleStatus("ACTIVE");

        service.retire("PLUS", 2, "admin");

        assertThat(version.getPublicationStatus()).isEqualTo("RETIRED");
        assertThat(plan.getLifecycleStatus()).isEqualTo("RETIRED");
    }

    @Test
    void retire_isANoOpWhenAlreadyRetiredAndLeavesNonActivePlansAlone() {
        version.setPublicationStatus("RETIRED");
        service.retire("PLUS", 2, "admin");
        verify(catalog, never()).saveVersion(any());

        version.setPublicationStatus("PUBLISHED");
        service.retire("PLUS", 2, "admin");
        assertThat(plan.getLifecycleStatus()).isEqualTo("DRAFT");
        verify(catalog, never()).savePlan(any());
    }

    @Test
    void publishedPlan_throwsWhenThePlanHasNoPublishedVersion() {
        when(catalog.findPublishedVersions()).thenReturn(List.of());

        assertThatThrownBy(() -> service.publishedPlan("PLUS", "VN", null)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.publishedPlan("NOPE", "VN", null)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void publishedPlan_returnsTheNewestPublishedVersion() {
        when(catalog.findPublishedVersions()).thenReturn(List.of(version));
        when(catalog.findTranslation(any(), any())).thenReturn(Optional.empty());

        PublishedPlanView view = service.publishedPlan("PLUS", null, null);

        assertThat(view.version()).isEqualTo(2);
        assertThat(view.name()).isEqualTo("PLUS");
    }
}
