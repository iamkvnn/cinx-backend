package com.cinx.commerce.subscription.infrastructure.provider;

import com.cinx.commerce.shared.infrastructure.provider.StripeSignatureVerifier;
import com.cinx.commerce.subscription.application.BillingProvider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;

/** Stripe hosted Checkout adapter. Domain services depend only on BillingProvider. */
@Component
@ConditionalOnProperty(name = "cinx.subscription.provider", havingValue = "STRIPE")
@ConditionalOnProperty(name = "cinx.subscription.billing-enabled", havingValue = "true")
public class StripeBillingProvider implements BillingProvider {
    private static final String ITEMS = "items";
    private static final String SUBSCRIPTION = "subscription";
    private static final String PERIOD_START = "current_period_start";
    private static final String PERIOD_END = "current_period_end";
    private static final String SUBSCRIPTIONS = "/v1/subscriptions/";
    private static final String SUBSCRIPTION_BY_ID = "/v1/subscriptions/{id}";

    private final RestClient client;
    private final ObjectMapper objectMapper;
    private final StripeSignatureVerifier signatureVerifier;
    private final String secretKey;
    private final String apiVersion;
    private final String frontendBaseUrl;
    private final Clock clock;

    public StripeBillingProvider(RestClient.Builder builder,
                                 ObjectMapper objectMapper,
                                 Clock clock,
                                 @Value("${stripe.secret-key:}") String secretKey,
                                 @Value("${stripe.webhook-secret:}") String webhookSecret,
                                 @Value("${stripe.webhook-tolerance-seconds:300}") long toleranceSeconds,
                                 @Value("${stripe.api-version:2025-12-15.clover}") String apiVersion,
                                 @Value("${stripe.api-base-url:https://api.stripe.com}") String apiBaseUrl,
                                 @Value("${cinx.payment.frontend-base-url:http://localhost:5174}") String frontendBaseUrl) {
        if (secretKey == null || secretKey.isBlank()) {
            throw new IllegalStateException("Stripe provider requires stripe.secret-key");
        }
        this.secretKey = secretKey;
        this.client = builder.baseUrl(apiBaseUrl).build();
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.apiVersion = apiVersion;
        this.frontendBaseUrl = frontendBaseUrl.endsWith("/") ? frontendBaseUrl.substring(0, frontendBaseUrl.length() - 1) : frontendBaseUrl;
        this.signatureVerifier = new StripeSignatureVerifier(webhookSecret, clock, toleranceSeconds);
    }

    @Override
    public CheckoutSession createSubscriptionCheckout(CheckoutCommand command) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("mode", SUBSCRIPTION);
        form.add("line_items[0][price]", command.providerPriceReference());
        form.add("line_items[0][quantity]", "1");
        // Stripe needs absolute return URLs; the command carries internal paths
        form.add("success_url", frontendBaseUrl + command.successPath());
        form.add("cancel_url", frontendBaseUrl + command.cancelPath());
        form.add("client_reference_id", command.commandId());
        // the subscription carries the command, so its webhooks can be matched to this checkout
        form.add("subscription_data[metadata][cinx_command_id]", command.commandId());
        if (command.customerReference() != null && !command.customerReference().isBlank()) {
            form.add("customer", command.customerReference());
        }
        JsonNode body = client.post().uri("/v1/checkout/sessions")
                .headers(headers -> { headers.setBearerAuth(secretKey); headers.set("Stripe-Version", apiVersion);
                    headers.set("Idempotency-Key", "cinx_" + command.commandId()); })
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve().body(JsonNode.class);
        if (body == null || body.path("id").asText().isBlank() || body.path("url").asText().isBlank()) {
            throw new IllegalStateException("Stripe returned an invalid Checkout Session");
        }
        return new CheckoutSession(body.path("id").asText(), body.path("url").asText(),
                Instant.ofEpochSecond(body.path("expires_at").asLong(Instant.now(clock).plusSeconds(900).getEpochSecond())));
    }

    @Override
    public String createCustomer(String subjectReference, String email, String idempotencyKey) {
        JsonNode body = client.post().uri("/v1/customers")
                .headers(headers -> { headers.setBearerAuth(secretKey); headers.set("Stripe-Version", apiVersion);
                    headers.set("Idempotency-Key", idempotencyKey); })
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(email == null || email.isBlank() ? form("metadata[cinx_subject_ref]", subjectReference)
                        : form("metadata[cinx_subject_ref]", subjectReference, "email", email))
                .retrieve().body(JsonNode.class);
        if (body == null || body.path("id").asText().isBlank()) {
            throw new IllegalStateException("Stripe returned an invalid customer");
        }
        return body.path("id").asText();
    }

    @Override
    public void updateCustomerEmail(String customerRef, String email) {
        client.post().uri("/v1/customers/{id}", customerRef)
                .headers(headers -> { headers.setBearerAuth(secretKey); headers.set("Stripe-Version", apiVersion); })
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form("email", email))
                .retrieve().toBodilessEntity();
    }

    @Override
    public ChangeQuote previewChange(ChangeCommand command) {
        // Stripe computes the final proration at mutation time.  Keep the quote
        // provider-neutral and short lived; the command still requires the
        // provider confirmation before access changes.
        return new ChangeQuote(BigDecimal.ZERO, "VND", Instant.now(clock).plusSeconds(300), command.commandId());
    }

    @Override
    public ProviderSubscription changeSubscription(ChangeCommand command) {
        // Without the id of the item to replace, Stripe adds the price as a second item and the customer pays for both.
        JsonNode current = get(SUBSCRIPTIONS + command.providerSubscriptionRef());
        releasePendingSchedule(current);
        String itemId = current.path(ITEMS).path("data").path(0).path("id").asText();
        JsonNode body = client.post().uri(SUBSCRIPTION_BY_ID, command.providerSubscriptionRef())
                .headers(headers -> { headers.setBearerAuth(secretKey); headers.set("Stripe-Version", apiVersion);
                    headers.set("Idempotency-Key", "cinx_" + command.commandId()); })
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form("items[0][id]", itemId, "items[0][price]", command.providerPriceReference(),
                        "proration_behavior", "create_prorations"))
                .retrieve().body(JsonNode.class);
        return toProviderSubscription(body);
    }

    @Override
    public ProviderSubscription changeSubscriptionAtPeriodEnd(ChangeCommand command) {
        String key = "cinx_" + command.commandId();
        JsonNode current = get(SUBSCRIPTIONS + command.providerSubscriptionRef());
        String scheduleId = current.path("schedule").asText("");
        if (scheduleId.isBlank()) {
            scheduleId = post("/v1/subscription_schedules", key + "_schedule",
                    form("from_subscription", command.providerSubscriptionRef())).path("id").asText();
        }
        JsonNode schedule = get("/v1/subscription_schedules/" + scheduleId);
        JsonNode phase = schedule.path("phases").path(0);
        JsonNode item = phase.path(ITEMS).path(0);
        String interval = get("/v1/prices/" + command.providerPriceReference()).path("recurring").path("interval").asText("month");
        post("/v1/subscription_schedules/" + scheduleId, key + "_phases", form(
                "end_behavior", "release",
                "phases[0][start_date]", phase.path("start_date").asText(),
                "phases[0][end_date]", phase.path("end_date").asText(),
                "phases[0][items][0][price]", priceId(item.path("price")),
                "phases[0][items][0][quantity]", item.path("quantity").asText("1"),
                "phases[1][items][0][price]", command.providerPriceReference(),
                "phases[1][items][0][quantity]", "1",
                "phases[1][duration][interval]", interval,
                "phases[1][duration][interval_count]", "1",
                "phases[1][proration_behavior]", "none"));
        return toProviderSubscription(get(SUBSCRIPTIONS + command.providerSubscriptionRef()));
    }

    /**
     * A subscription that sits on a schedule refuses a cancellation, and an upgrade made beside the schedule would be
     * overridden when its next phase starts, so a pending period-end change is released before either.
     */
    private void releasePendingSchedule(JsonNode subscription) {
        String schedule = subscription.path("schedule").asText("");
        if (!schedule.isBlank()) {
            post("/v1/subscription_schedules/" + schedule + "/release", "cinx_release_" + schedule, new LinkedMultiValueMap<>());
        }
    }

    @Override
    public ProviderSubscription releaseScheduledChange(String providerSubscriptionRef, String commandId) {
        JsonNode current = get(SUBSCRIPTIONS + providerSubscriptionRef);
        // /cancel would cancel the subscription itself; /release only detaches the schedule
        if (current.path("schedule").asText("").isBlank()) return toProviderSubscription(current);
        releasePendingSchedule(current);
        return toProviderSubscription(get(SUBSCRIPTIONS + providerSubscriptionRef));
    }

    private static String priceId(JsonNode price) {
        return price.isObject() ? price.path("id").asText() : price.asText();
    }

    private JsonNode get(String path) {
        return client.get().uri(path)
                .headers(headers -> { headers.setBearerAuth(secretKey); headers.set("Stripe-Version", apiVersion); })
                .retrieve().body(JsonNode.class);
    }

    private JsonNode post(String path, String idempotencyKey, MultiValueMap<String, String> body) {
        return client.post().uri(path)
                .headers(headers -> { headers.setBearerAuth(secretKey); headers.set("Stripe-Version", apiVersion);
                    headers.set("Idempotency-Key", idempotencyKey); })
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(body)
                .retrieve().body(JsonNode.class);
    }

    @Override
    public ProviderSubscription cancelAtPeriodEnd(String providerSubscriptionRef) {
        return cancelAtPeriodEnd(providerSubscriptionRef, "cancel_" + providerSubscriptionRef);
    }

    @Override
    public ProviderSubscription cancelAtPeriodEnd(String providerSubscriptionRef, String commandId) {
        releasePendingSchedule(get(SUBSCRIPTIONS + providerSubscriptionRef));
        JsonNode body = client.post().uri(SUBSCRIPTION_BY_ID, providerSubscriptionRef)
                .headers(headers -> { headers.setBearerAuth(secretKey); headers.set("Stripe-Version", apiVersion);
                    headers.set("Idempotency-Key", "cinx_" + commandId); })
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form("cancel_at_period_end", "true"))
                .retrieve().body(JsonNode.class);
        return toProviderSubscription(body);
    }

    @Override
    public ProviderSubscription resume(String providerSubscriptionRef) {
        return resume(providerSubscriptionRef, "resume_" + providerSubscriptionRef);
    }

    @Override
    public ProviderSubscription resume(String providerSubscriptionRef, String commandId) {
        JsonNode body = client.post().uri(SUBSCRIPTION_BY_ID, providerSubscriptionRef)
                .headers(headers -> { headers.setBearerAuth(secretKey); headers.set("Stripe-Version", apiVersion);
                    headers.set("Idempotency-Key", "cinx_" + commandId); })
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form("cancel_at_period_end", "false"))
                .retrieve().body(JsonNode.class);
        return toProviderSubscription(body);
    }

    @Override
    public ProviderSubscription fetchSubscription(String providerSubscriptionRef) {
        JsonNode body = client.get().uri(SUBSCRIPTION_BY_ID, providerSubscriptionRef)
                .headers(headers -> { headers.setBearerAuth(secretKey); headers.set("Stripe-Version", apiVersion); })
                .retrieve().body(JsonNode.class);
        if (body == null) throw new IllegalStateException("Stripe returned an empty subscription");
        return toProviderSubscription(body);
    }

    private ProviderSubscription toProviderSubscription(JsonNode body) {
        if (body == null || body.path("id").asText().isBlank()) {
            throw new IllegalStateException("Stripe returned an invalid subscription");
        }
        // From API 2025-03-31 the period moved from the subscription to its first item
        JsonNode firstItem = body.path(ITEMS).path("data").path(0);
        long periodStart = body.path(PERIOD_START).asLong(firstItem.path(PERIOD_START).asLong(0L));
        long periodEnd = body.path(PERIOD_END).asLong(firstItem.path(PERIOD_END).asLong(0L));
        long providerVersion = body.path("updated").asLong(body.path("created").asLong(0L));
        return new ProviderSubscription(body.path("id").asText(), body.path("status").asText(),
                periodStart > 0 ? Instant.ofEpochSecond(periodStart) : null,
                periodEnd > 0 ? Instant.ofEpochSecond(periodEnd) : null,
                body.path("cancel_at_period_end").asBoolean(false), providerVersion);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** An invoice names its subscription in `subscription` before API 2025-03-31 and in `parent.subscription_details` after it. */
    private static String subscriptionReference(JsonNode object) {
        String direct = object.path(SUBSCRIPTION).asText();
        if (!direct.isBlank()) return direct;
        String parent = object.path("parent").path("subscription_details").path(SUBSCRIPTION).asText();
        return parent.isBlank() ? object.path("id").asText() : parent;
    }

    private MultiValueMap<String, String> form(String... values) {
        if (values.length % 2 != 0) {
            throw new IllegalArgumentException("Stripe form values must be key/value pairs");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        for (int index = 0; index < values.length; index += 2) {
            form.add(values[index], values[index + 1]);
        }
        return form;
    }

    @Override
    public NormalizedWebhook verifyAndParseWebhook(byte[] rawBody, ProviderHeaders headers) {
        signatureVerifier.verify(rawBody, headers.signature());
        try {
            JsonNode root = objectMapper.readTree(rawBody);
            JsonNode object = root.path("data").path("object");
            long providerObjectVersion = object.path("updated").asLong(root.path("created").asLong());
            String objectReference = subscriptionReference(object);
            boolean subscription = SUBSCRIPTION.equals(object.path("object").asText());
            JsonNode firstItem = object.path(ITEMS).path("data").path(0);
            long periodStart = object.path(PERIOD_START).asLong(firstItem.path(PERIOD_START).asLong(0L));
            long periodEnd = object.path(PERIOD_END).asLong(firstItem.path(PERIOD_END).asLong(0L));
            return new NormalizedWebhook(root.path("id").asText(), objectReference,
                    providerObjectVersion, root.path("type").asText(),
                    object.path("status").asText(), Instant.ofEpochSecond(root.path("created").asLong()),
                    subscription ? blankToNull(object.path("metadata").path("cinx_command_id").asText()) : null,
                    subscription ? blankToNull(object.path("customer").asText()) : null,
                    subscription ? blankToNull(firstItem.path("price").path("id").asText()) : null,
                    subscription && periodStart > 0 ? Instant.ofEpochSecond(periodStart) : null,
                    subscription && periodEnd > 0 ? Instant.ofEpochSecond(periodEnd) : null,
                    subscription && object.path("cancel_at_period_end").asBoolean(false));
        } catch (Exception exception) {
            throw new IllegalArgumentException("Invalid Stripe webhook payload", exception);
        }
    }
}
