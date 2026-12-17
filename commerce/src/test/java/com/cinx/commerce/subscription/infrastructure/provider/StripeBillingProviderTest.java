package com.cinx.commerce.subscription.infrastructure.provider;

import com.cinx.commerce.subscription.application.BillingProvider.ChangeCommand;
import com.cinx.commerce.subscription.application.BillingProvider.CheckoutCommand;
import com.cinx.commerce.subscription.application.BillingProvider.CheckoutSession;
import com.cinx.commerce.subscription.application.BillingProvider.NormalizedWebhook;
import com.cinx.commerce.subscription.application.BillingProvider.ProviderHeaders;
import com.cinx.commerce.subscription.application.BillingProvider.ProviderSubscription;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** The Stripe subscription adapter against a stubbed API: request shape, idempotency keys and response mapping. */
class StripeBillingProviderTest {
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final String BASE = "https://stripe.example.test";

    private MockRestServiceServer server;
    private StripeBillingProvider provider;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        provider = new StripeBillingProvider(builder, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC),
                "sk_test", "whsec_test", 300, "2024-06-20", BASE, "https://app.example.test/");
    }

    @Test
    void constructor_refusesAMissingSecretKey() {
        assertThatThrownBy(() -> new StripeBillingProvider(RestClient.builder(), new ObjectMapper(), Clock.systemUTC(),
                " ", "w", 300, "v", BASE, "https://app.example.test")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void createCheckout_sendsSubscriptionModeWithAnIdempotencyKeyAndMapsTheSession() {
        server.expect(requestTo(BASE + "/v1/checkout/sessions")).andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer sk_test"))
                .andExpect(header("Stripe-Version", "2024-06-20"))
                .andExpect(header("Idempotency-Key", "cinx_cmd1"))
                .andExpect(content().formDataContains(Map.of("mode", "subscription", "line_items[0][price]", "price_1",
                        "client_reference_id", "cmd1", "success_url", "https://app.example.test/ok",
                        "cancel_url", "https://app.example.test/no", "customer", "cus_1",
                        "subscription_data[metadata][cinx_command_id]", "cmd1")))
                .andRespond(withSuccess("{\"id\":\"cs_1\",\"url\":\"https://pay\",\"expires_at\":1790000000}", MediaType.APPLICATION_JSON));

        CheckoutSession session = provider.createSubscriptionCheckout(new CheckoutCommand("cmd1", "cus_1", "price_1", "/ok", "/no"));

        assertThat(session.providerSessionReference()).isEqualTo("cs_1");
        assertThat(session.checkoutUrl()).isEqualTo("https://pay");
        assertThat(session.expiresAt()).isEqualTo(Instant.ofEpochSecond(1790000000L));
        server.verify();
    }

    @Test
    void createCheckout_defaultsExpiryToFifteenMinutesWhenStripeOmitsIt() {
        server.expect(requestTo(BASE + "/v1/checkout/sessions"))
                .andRespond(withSuccess("{\"id\":\"cs_1\",\"url\":\"https://pay\"}", MediaType.APPLICATION_JSON));

        CheckoutSession session = provider.createSubscriptionCheckout(new CheckoutCommand("c", "u", "p", "/ok", "/no"));

        assertThat(session.expiresAt()).isEqualTo(NOW.plusSeconds(900));
    }

    @Test
    void createCheckout_rejectsASessionWithoutAUrl() {
        server.expect(requestTo(BASE + "/v1/checkout/sessions"))
                .andRespond(withSuccess("{\"id\":\"cs_1\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> provider.createSubscriptionCheckout(new CheckoutCommand("c", "u", "p", "/ok", "/no")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("invalid Checkout Session");
    }

    @Test
    void previewChange_isAFreeShortLivedQuoteCarryingTheCommandId() {
        var quote = provider.previewChange(new ChangeCommand("cmd2", "sub_1", "price_2"));

        assertThat(quote.amountDue()).isEqualByComparingTo("0");
        assertThat(quote.currency()).isEqualTo("VND");
        assertThat(quote.expiresAt()).isEqualTo(NOW.plusSeconds(300));
        assertThat(quote.fingerprint()).isEqualTo("cmd2");
    }

    @Test
    void changeSubscription_replacesTheCurrentItemWithProrationAndMapsPeriods() {
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"items\":{\"data\":[{\"id\":\"si_1\"}]}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "cinx_cmd3"))
                .andExpect(content().formDataContains(Map.of("items[0][id]", "si_1", "items[0][price]", "price_2", "proration_behavior", "create_prorations")))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"status\":\"active\",\"current_period_start\":1000,\"current_period_end\":2000,"
                        + "\"cancel_at_period_end\":false,\"created\":5}", MediaType.APPLICATION_JSON));

        ProviderSubscription sub = provider.changeSubscription(new ChangeCommand("cmd3", "sub_1", "price_2"));

        assertThat(sub.reference()).isEqualTo("sub_1");
        assertThat(sub.periodStart()).isEqualTo(Instant.ofEpochSecond(1000));
        assertThat(sub.periodEnd()).isEqualTo(Instant.ofEpochSecond(2000));
        assertThat(sub.providerVersion()).isEqualTo(5);
    }

    @Test
    void changeSubscriptionAtPeriodEnd_putsTheNewPriceInASecondPhaseWithoutProration() {
        String subscription = "{\"id\":\"sub_1\",\"status\":\"active\",\"current_period_start\":1000,\"current_period_end\":2000,\"created\":5,\"schedule\":null}";
        String schedule = "{\"id\":\"sub_sched_1\",\"phases\":[{\"start_date\":1000,\"end_date\":2000,\"items\":[{\"price\":\"price_old\",\"quantity\":1}]}]}";
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(subscription, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscription_schedules")).andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of("from_subscription", "sub_1")))
                .andRespond(withSuccess("{\"id\":\"sub_sched_1\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscription_schedules/sub_sched_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(schedule, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/prices/price_new")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"recurring\":{\"interval\":\"year\"}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscription_schedules/sub_sched_1")).andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.ofEntries(
                        Map.entry("end_behavior", "release"),
                        Map.entry("phases[0][start_date]", "1000"), Map.entry("phases[0][end_date]", "2000"),
                        Map.entry("phases[0][items][0][price]", "price_old"), Map.entry("phases[0][items][0][quantity]", "1"),
                        Map.entry("phases[1][items][0][price]", "price_new"), Map.entry("phases[1][items][0][quantity]", "1"),
                        Map.entry("phases[1][duration][interval]", "year"), Map.entry("phases[1][duration][interval_count]", "1"),
                        Map.entry("phases[1][proration_behavior]", "none"))))
                .andRespond(withSuccess(schedule, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(subscription, MediaType.APPLICATION_JSON));

        ProviderSubscription sub = provider.changeSubscriptionAtPeriodEnd(new ChangeCommand("cmd4", "sub_1", "price_new"));

        assertThat(sub.reference()).isEqualTo("sub_1");
        server.verify();
    }

    @Test
    void changeSubscriptionAtPeriodEnd_reusesTheScheduleTheSubscriptionAlreadyHas() {
        String subscription = "{\"id\":\"sub_1\",\"status\":\"active\",\"created\":5,\"schedule\":\"sub_sched_9\"}";
        String schedule = "{\"id\":\"sub_sched_9\",\"phases\":[{\"start_date\":1000,\"end_date\":2000,\"items\":[{\"price\":{\"id\":\"price_old\"},\"quantity\":2}]}]}";
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andRespond(withSuccess(subscription, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscription_schedules/sub_sched_9")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(schedule, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/prices/price_new")).andRespond(withSuccess("{\"recurring\":{\"interval\":\"month\"}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscription_schedules/sub_sched_9")).andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of("phases[0][items][0][price]", "price_old", "phases[0][items][0][quantity]", "2",
                        "phases[1][duration][interval]", "month")))
                .andRespond(withSuccess(schedule, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andRespond(withSuccess(subscription, MediaType.APPLICATION_JSON));

        provider.changeSubscriptionAtPeriodEnd(new ChangeCommand("cmd5", "sub_1", "price_new"));

        server.verify();
    }

    @Test
    void releaseScheduledChange_releasesTheScheduleAndNeverCancelsIt() {
        String subscription = "{\"id\":\"sub_1\",\"status\":\"active\",\"created\":5,\"schedule\":\"sub_sched_9\"}";
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(subscription, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscription_schedules/sub_sched_9/release")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "cinx_release_sub_sched_9"))
                .andRespond(withSuccess("{\"id\":\"sub_sched_9\",\"status\":\"released\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"status\":\"active\",\"created\":5,\"schedule\":null}", MediaType.APPLICATION_JSON));

        assertThat(provider.releaseScheduledChange("sub_1", "cmd7").reference()).isEqualTo("sub_1");

        server.verify();
    }

    @Test
    void releaseScheduledChange_doesNothingWhenNoScheduleIsAttached() {
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"status\":\"active\",\"created\":5,\"schedule\":null}", MediaType.APPLICATION_JSON));

        assertThat(provider.releaseScheduledChange("sub_1", "cmd7").reference()).isEqualTo("sub_1");

        server.verify();
    }

    @Test
    void cancelAndResume_deriveStableIdempotencyKeysFromTheSubscription() {
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"schedule\":null}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(header("Idempotency-Key", "cinx_cancel_sub_1"))
                .andExpect(content().formDataContains(Map.of("cancel_at_period_end", "true")))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"status\":\"active\",\"cancel_at_period_end\":true,\"updated\":9}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(header("Idempotency-Key", "cinx_resume_sub_1"))
                .andExpect(content().formDataContains(Map.of("cancel_at_period_end", "false")))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"status\":\"active\"}", MediaType.APPLICATION_JSON));

        ProviderSubscription canceled = provider.cancelAtPeriodEnd("sub_1");
        ProviderSubscription resumed = provider.resume("sub_1");

        assertThat(canceled.cancelAtPeriodEnd()).isTrue();
        assertThat(canceled.providerVersion()).isEqualTo(9);
        assertThat(canceled.periodStart()).isNull();
        assertThat(resumed.cancelAtPeriodEnd()).isFalse();
        server.verify();
    }

    @Test
    void cancel_releasesThePendingScheduleFirst() {
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"schedule\":\"sub_sched_1\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscription_schedules/sub_sched_1/release")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"id\":\"sub_sched_1\",\"status\":\"released\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of("cancel_at_period_end", "true")))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"status\":\"active\",\"cancel_at_period_end\":true}", MediaType.APPLICATION_JSON));

        assertThat(provider.cancelAtPeriodEnd("sub_1", "c1").cancelAtPeriodEnd()).isTrue();
        server.verify();
    }

    @Test
    void changeSubscription_releasesThePendingScheduleBeforeTheItemIsReplaced() {
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"schedule\":\"sub_sched_1\",\"items\":{\"data\":[{\"id\":\"si_1\"}]}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscription_schedules/sub_sched_1/release")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"id\":\"sub_sched_1\",\"status\":\"released\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of("items[0][id]", "si_1", "items[0][price]", "price_2")))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"status\":\"active\",\"created\":5}", MediaType.APPLICATION_JSON));

        provider.changeSubscription(new ChangeCommand("cmd6", "sub_1", "price_2"));

        server.verify();
    }

    @Test
    void cancelAndResume_withAnExplicitCommandIdUseIt() {
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"schedule\":null}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(header("Idempotency-Key", "cinx_c9"))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"status\":\"active\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(header("Idempotency-Key", "cinx_r9"))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"status\":\"active\"}", MediaType.APPLICATION_JSON));

        provider.cancelAtPeriodEnd("sub_1", "c9");
        provider.resume("sub_1", "r9");

        server.verify();
    }

    @Test
    void fetchSubscription_rejectsAResponseWithoutAnId() {
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"status\":\"active\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> provider.fetchSubscription("sub_1")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void fetchSubscription_mapsStatus() {
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1"))
                .andRespond(withSuccess("{\"id\":\"sub_1\",\"status\":\"past_due\"}", MediaType.APPLICATION_JSON));

        assertThat(provider.fetchSubscription("sub_1").status()).isEqualTo("past_due");
    }

    @Test
    void fetchSubscription_readsThePeriodFromTheFirstItemOnNewerApiVersions() {
        server.expect(requestTo(BASE + "/v1/subscriptions/sub_1")).andRespond(withSuccess(
                "{\"id\":\"sub_1\",\"status\":\"active\",\"items\":{\"data\":[{\"current_period_start\":1000,\"current_period_end\":2000}]}}",
                MediaType.APPLICATION_JSON));

        ProviderSubscription subscription = provider.fetchSubscription("sub_1");

        assertThat(subscription.periodStart()).isEqualTo(Instant.ofEpochSecond(1000));
        assertThat(subscription.periodEnd()).isEqualTo(Instant.ofEpochSecond(2000));
    }

    private static String sign(long timestamp, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("whsec_test".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void createCustomer_keepsTheUserOnTheCustomerAndUsesTheKeyForRetries() {
        server.expect(requestTo(BASE + "/v1/customers")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "cinx_customer_s1"))
                .andExpect(content().formDataContains(Map.of("metadata[cinx_subject_ref]", "user-1", "email", "u@example.com")))
                .andRespond(withSuccess("{\"id\":\"cus_9\"}", MediaType.APPLICATION_JSON));

        assertThat(provider.createCustomer("user-1", "u@example.com", "cinx_customer_s1")).isEqualTo("cus_9");
        server.verify();
    }

    @Test
    void createCustomer_withoutAnEmailSendsNoEmailField() {
        server.expect(requestTo(BASE + "/v1/customers")).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("metadata%5Bcinx_subject_ref%5D=user-1"))
                .andRespond(withSuccess("{\"id\":\"cus_8\"}", MediaType.APPLICATION_JSON));

        assertThat(provider.createCustomer("user-1", null, "cinx_customer_s1")).isEqualTo("cus_8");
        server.verify();
    }

    @Test
    void updateCustomerEmail_setsTheEmailOfTheExistingCustomer() {
        server.expect(requestTo(BASE + "/v1/customers/cus_9")).andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of("email", "u@example.com")))
                .andRespond(withSuccess("{\"id\":\"cus_9\"}", MediaType.APPLICATION_JSON));

        provider.updateCustomerEmail("cus_9", "u@example.com");
        server.verify();
    }

    @Test
    void webhook_ofASubscriptionCarriesTheCheckoutCommandTheCustomerThePriceAndThePeriod() throws Exception {
        String body = "{\"id\":\"evt_2\",\"type\":\"customer.subscription.created\",\"created\":" + NOW.getEpochSecond()
                + ",\"data\":{\"object\":{\"object\":\"subscription\",\"id\":\"sub_9\",\"status\":\"active\",\"customer\":\"cus_9\","
                + "\"cancel_at_period_end\":true,\"metadata\":{\"cinx_command_id\":\"cmd-7\"},\"items\":{\"data\":[{\"price\":{\"id\":\"price_7\"},"
                + "\"current_period_start\":1790000000,\"current_period_end\":1792592000}]}}}}";

        NormalizedWebhook hook = provider.verifyAndParseWebhook(body.getBytes(StandardCharsets.UTF_8),
                new ProviderHeaders(sign(NOW.getEpochSecond(), body), null, null));

        assertThat(hook.objectReference()).isEqualTo("sub_9");
        assertThat(hook.commandId()).isEqualTo("cmd-7");
        assertThat(hook.customerReference()).isEqualTo("cus_9");
        assertThat(hook.priceReference()).isEqualTo("price_7");
        assertThat(hook.periodStart()).isEqualTo(Instant.ofEpochSecond(1790000000L));
        assertThat(hook.periodEnd()).isEqualTo(Instant.ofEpochSecond(1792592000L));
        assertThat(hook.cancelAtPeriodEnd()).isTrue();
    }

    @Test
    void webhook_ofAnInvoiceCarriesNoneOfTheSubscriptionFields() throws Exception {
        String body = "{\"id\":\"evt_3\",\"type\":\"invoice.payment_failed\",\"created\":" + NOW.getEpochSecond()
                + ",\"data\":{\"object\":{\"object\":\"invoice\",\"id\":\"in_1\",\"subscription\":\"sub_1\",\"customer\":\"cus_1\"}}}";

        NormalizedWebhook hook = provider.verifyAndParseWebhook(body.getBytes(StandardCharsets.UTF_8),
                new ProviderHeaders(sign(NOW.getEpochSecond(), body), null, null));

        assertThat(hook.commandId()).isNull();
        assertThat(hook.customerReference()).isNull();
        assertThat(hook.priceReference()).isNull();
        assertThat(hook.periodEnd()).isNull();
        assertThat(hook.cancelAtPeriodEnd()).isFalse();
    }

    @Test
    void webhook_withAValidSignatureIsNormalisedToTheSubscriptionReference() throws Exception {
        String body = "{\"id\":\"evt_1\",\"type\":\"invoice.paid\",\"created\":" + NOW.getEpochSecond()
                + ",\"data\":{\"object\":{\"id\":\"in_1\",\"subscription\":\"sub_1\",\"status\":\"paid\"}}}";

        NormalizedWebhook hook = provider.verifyAndParseWebhook(body.getBytes(StandardCharsets.UTF_8),
                new ProviderHeaders(sign(NOW.getEpochSecond(), body), null, null));

        assertThat(hook.providerEventId()).isEqualTo("evt_1");
        assertThat(hook.objectReference()).isEqualTo("sub_1");
        assertThat(hook.eventType()).isEqualTo("invoice.paid");
        assertThat(hook.occurredAt()).isEqualTo(NOW);
        assertThat(hook.objectVersion()).isEqualTo(NOW.getEpochSecond());
    }

    @Test
    void webhook_fallsBackToTheObjectIdWhenThereIsNoSubscriptionField() throws Exception {
        String body = "{\"id\":\"evt_2\",\"type\":\"customer.subscription.updated\",\"created\":1,\"data\":{\"object\":{\"id\":\"sub_9\",\"updated\":7}}}";

        NormalizedWebhook hook = provider.verifyAndParseWebhook(body.getBytes(StandardCharsets.UTF_8),
                new ProviderHeaders(sign(NOW.getEpochSecond(), body), null, null));

        assertThat(hook.objectReference()).isEqualTo("sub_9");
        assertThat(hook.objectVersion()).isEqualTo(7);
    }

    @Test
    void webhook_readsTheSubscriptionOfAnInvoiceFromItsParentOnNewerApiVersions() throws Exception {
        String body = "{\"id\":\"evt_4\",\"type\":\"invoice.payment_failed\",\"created\":" + NOW.getEpochSecond()
                + ",\"data\":{\"object\":{\"id\":\"in_4\",\"status\":\"open\","
                + "\"parent\":{\"subscription_details\":{\"subscription\":\"sub_4\"}}}}}";

        NormalizedWebhook hook = provider.verifyAndParseWebhook(body.getBytes(StandardCharsets.UTF_8),
                new ProviderHeaders(sign(NOW.getEpochSecond(), body), null, null));

        assertThat(hook.objectReference()).isEqualTo("sub_4");
    }

    @Test
    void webhook_withATamperedBodyOrStaleTimestampIsRefused() throws Exception {
        String body = "{\"id\":\"evt_3\"}";
        String signature = sign(NOW.getEpochSecond(), body);

        assertThatThrownBy(() -> provider.verifyAndParseWebhook("{\"id\":\"evt_X\"}".getBytes(StandardCharsets.UTF_8),
                new ProviderHeaders(signature, null, null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> provider.verifyAndParseWebhook(body.getBytes(StandardCharsets.UTF_8),
                new ProviderHeaders(sign(NOW.getEpochSecond() - 301, body), null, null))).hasMessageContaining("replay tolerance");
    }

    @Test
    void webhook_withAValidSignatureButNonJsonBodyIsInvalid() throws Exception {
        String body = "not json";

        assertThatThrownBy(() -> provider.verifyAndParseWebhook(body.getBytes(StandardCharsets.UTF_8),
                new ProviderHeaders(sign(NOW.getEpochSecond(), body), null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Invalid Stripe webhook payload");
    }
}
