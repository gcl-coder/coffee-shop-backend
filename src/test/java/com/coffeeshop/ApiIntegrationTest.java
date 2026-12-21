package com.coffeeshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:coffeeshop-api-tests;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"
})
class ApiIntegrationTest {

    private static final String OWNER_AUTH = "Basic " + Base64.getEncoder()
            .encodeToString("owner:coffee123".getBytes(StandardCharsets.UTF_8));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void reset() {
        DbReset.reset(jdbc);
    }

    @Test
    void menuReturnsSeedCatalogueWithStockAndActiveOffer() throws Exception {
        mockMvc.perform(get("/api/v1/menu"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.categories.length()").value(2))
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].id").value("cappuccino"))
                .andExpect(jsonPath("$.items[0].priceMinor").value(450))
                .andExpect(jsonPath("$.items[0].availableStock").value(10))
                .andExpect(jsonPath("$.items[0].available").value(true))
                .andExpect(jsonPath("$.comboOffers[0].id").value("coffee-pastry"))
                .andExpect(jsonPath("$.comboOffers[0].bundlePriceMinor").value(700))
                .andExpect(jsonPath("$.comboOffers[0].active").value(true));
    }

    @Test
    void createOrderProducesAuthoritativePriceSnapshot() throws Exception {
        JsonNode order = createOrder("key-price-0001", "Alex", "cappuccino", 2, "croissant", 1);

        assertThat(order.get("status").asText()).isEqualTo("PENDING_PAYMENT");
        assertThat(order.get("orderNumber").asText()).isEqualTo("C-1001");
        assertThat(order.get("subtotalMinor").asLong()).isEqualTo(1250);
        assertThat(order.get("discountMinor").asLong()).isEqualTo(100);
        assertThat(order.get("totalMinor").asLong()).isEqualTo(1150);
        assertThat(order.get("lines").get(0).get("lineTotalMinor").asLong()).isEqualTo(900);
        assertThat(order.get("paidAt").isNull()).isTrue();

        // A later catalogue price change must not alter the stored order snapshot.
        jdbc.update("UPDATE products SET price_minor = 999 WHERE id = 'cappuccino'");
        jdbc.update("UPDATE combo_offers SET bundle_price_minor = 1 WHERE id = 'coffee-pastry'");

        mockMvc.perform(get("/api/v1/orders/{id}", order.get("id").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subtotalMinor").value(1250))
                .andExpect(jsonPath("$.discountMinor").value(100))
                .andExpect(jsonPath("$.totalMinor").value(1150))
                .andExpect(jsonPath("$.lines[0].unitPriceMinor").value(450));
    }

    @Test
    void invalidQuantityIsRejectedWithoutPersistingAnOrder() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-bad-qty-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":0}]}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-bad-qty-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":21}]}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        assertThat(orderCount()).isZero();
    }

    @Test
    void invalidItemAndBlankNameAreRejectedConsistently() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-unknown-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"Alex","items":[{"itemId":"unicorn","quantity":1}]}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNKNOWN_ITEM"));

        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-blank-name")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"   ","items":[{"itemId":"cookie","quantity":1}]}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"Alex","items":[{"itemId":"cookie","quantity":1}]}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_IDEMPOTENCY_KEY"));

        assertThat(orderCount()).isZero();
    }

    @Test
    void quantityBeyondAvailableStockIsRejectedAtCreation() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-overstock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"Alex","items":[{"itemId":"cookie","quantity":20}]}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        assertThat(orderCount()).isZero();
    }

    @Test
    void duplicateCreateWithSameKeyAndPayloadReplaysOriginalResponse() throws Exception {
        String body = """
                {"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":2},{"itemId":"croissant","quantity":1}]}
                """;
        MvcResult first = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-replay-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        MvcResult second = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-replay-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        assertThat(second.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());
        assertThat(orderCount()).isEqualTo(1);
    }

    @Test
    void duplicateKeyWithDifferentPayloadReturnsConflictAndLeavesOrderUnchanged() throws Exception {
        JsonNode original = createOrder("key-conflict-01", "Alex", "cappuccino", 2, "croissant", 1);

        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-conflict-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"Alex","items":[{"itemId":"cookie","quantity":1}]}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        assertThat(orderCount()).isEqualTo(1);
        mockMvc.perform(get("/api/v1/orders/{id}", original.get("id").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalMinor").value(1150))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));
    }

    @Test
    void declinedPaymentKeepsOrderPendingAndStockUntouched() throws Exception {
        JsonNode order = createOrder("key-decline-001", "Alex", "cappuccino", 2, "croissant", 1);
        String orderId = order.get("id").asText();

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-decline-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"DECLINE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DECLINED"))
                .andExpect(jsonPath("$.order.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.order.paidAt").isEmpty());

        assertThat(stockOf("cappuccino")).isEqualTo(10);
        assertThat(stockOf("croissant")).isEqualTo(8);

        mockMvc.perform(get("/api/v1/orders/{id}/receipt", orderId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_PAID"));

        // A later attempt with a new key can still approve the order.
        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-approve-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("APPROVED"))
                .andExpect(jsonPath("$.order.status").value("PAID"))
                .andExpect(jsonPath("$.order.paidAt").isNotEmpty());

        assertThat(stockOf("cappuccino")).isEqualTo(8);
        assertThat(stockOf("croissant")).isEqualTo(7);
    }

    @Test
    void approvedPaymentIsRecordedOnceEvenWhenRetriedWithDifferentKeys() throws Exception {
        JsonNode order = createOrder("key-approve-001", "Alex", "cappuccino", 2, "croissant", 1);
        String orderId = order.get("id").asText();

        MvcResult first = mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-once-000001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode firstBody = objectMapper.readTree(first.getResponse().getContentAsString());

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-once-000001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk());

        // Different key after PAID: harmless replay, no second stock deduction.
        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-once-000002")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("APPROVED"))
                .andExpect(jsonPath("$.order.status").value("PAID"));

        // Declining an already paid order is rejected and does not regress the state.
        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-once-000003")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"DECLINE\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_ALREADY_PAID"));

        assertThat(stockOf("cappuccino")).isEqualTo(8);
        assertThat(stockOf("croissant")).isEqualTo(7);

        mockMvc.perform(get("/api/v1/orders/{id}", orderId))
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.paidAt").value(firstBody.get("order").get("paidAt").asText()));

        mockMvc.perform(get("/api/v1/orders/{id}/receipt", orderId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderNumber").value("C-1001"))
                .andExpect(jsonPath("$.customerName").value("Alex"))
                .andExpect(jsonPath("$.subtotalMinor").value(1250))
                .andExpect(jsonPath("$.discountMinor").value(100))
                .andExpect(jsonPath("$.totalMinor").value(1150))
                .andExpect(jsonPath("$.lines.length()").value(2));

        assertThat(receiptCount()).isEqualTo(1);
    }

    @Test
    void paymentForUnknownOrderReturnsNotFound() throws Exception {
        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", UUID.randomUUID())
                        .header("Idempotency-Key", "pay-unknown-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));

        mockMvc.perform(get("/api/v1/orders/{id}", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));

        mockMvc.perform(get("/api/v1/orders/{id}/receipt", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));

        mockMvc.perform(get("/api/v1/orders/{id}", "not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ORDER_ID"));
    }

    @Test
    void paymentReusingKeyWithDifferentOutcomeConflicts() throws Exception {
        JsonNode order = createOrder("key-pay-conflict", "Alex", "cookie", 1);
        String orderId = order.get("id").asText();

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-conflict-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"DECLINE\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-conflict-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        mockMvc.perform(get("/api/v1/orders/{id}", orderId))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));
        assertThat(stockOf("cookie")).isEqualTo(12);
    }

    @Test
    void approvalFailsAtomicallyWhenStockIsInsufficient() throws Exception {
        // Two pending orders each want 4 cappuccinos; stock is 10, but after lowering stock
        // to 5 the first approval succeeds and the second must fail without partial effects.
        JsonNode first = createOrder("key-atomic-0001", "Alex", "cappuccino", 4);
        JsonNode second = createOrder("key-atomic-0002", "Blake", "cappuccino", 4);
        jdbc.update("UPDATE products SET stock = 5 WHERE id = 'cappuccino'");

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", first.get("id").asText())
                        .header("Idempotency-Key", "pay-atomic-0001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("APPROVED"));
        assertThat(stockOf("cappuccino")).isEqualTo(1);

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", second.get("id").asText())
                        .header("Idempotency-Key", "pay-atomic-0002")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));

        assertThat(stockOf("cappuccino")).isEqualTo(1);
        mockMvc.perform(get("/api/v1/orders/{id}", second.get("id").asText()))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));
    }

    @Test
    void ownerQueueRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/owner/orders"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists("WWW-Authenticate"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        String wrongPassword = "Basic " + Base64.getEncoder()
                .encodeToString("owner:wrong".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(get("/api/v1/owner/orders").header("Authorization", wrongPassword))
                .andExpect(status().isUnauthorized());

        String wrongUser = "Basic " + Base64.getEncoder()
                .encodeToString("someone:coffee123".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(get("/api/v1/owner/orders").header("Authorization", wrongUser))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void ownerQueueListsPaidOrdersInDeterministicOrderAndExcludesPending() throws Exception {
        JsonNode pending = createOrder("key-queue-pend01", "Pending", "cookie", 1);
        JsonNode firstPaid = createOrder("key-queue-000001", "First", "cookie", 1);
        JsonNode secondPaid = createOrder("key-queue-000002", "Second", "cookie", 1);
        JsonNode thirdPaid = createOrder("key-queue-000003", "Third", "cookie", 1);

        pay(secondPaid.get("id").asText(), "pay-queue-000002");
        pay(thirdPaid.get("id").asText(), "pay-queue-000003");
        pay(firstPaid.get("id").asText(), "pay-queue-000001");

        // Force two orders to share the exact same paidAt to exercise the tie-breaker.
        jdbc.update("UPDATE orders SET paid_at = ? WHERE order_number IN ('C-1003', 'C-1002')",
                java.time.OffsetDateTime.parse("2026-11-03T08:05:00Z"));
        jdbc.update("UPDATE orders SET paid_at = ? WHERE order_number = 'C-1004'",
                java.time.OffsetDateTime.parse("2026-11-03T08:01:00Z"));
        jdbc.update("UPDATE orders SET paid_at = ? WHERE order_number = 'C-1002'",
                java.time.OffsetDateTime.parse("2026-11-03T08:05:00Z"));

        mockMvc.perform(get("/api/v1/owner/orders").header("Authorization", OWNER_AUTH))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(3))
                .andExpect(jsonPath("$.orders[0].orderNumber").value("C-1004"))
                .andExpect(jsonPath("$.orders[1].orderNumber").value("C-1002"))
                .andExpect(jsonPath("$.orders[2].orderNumber").value("C-1003"))
                .andExpect(jsonPath("$.orders[*].status").value(
                        org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("PAID"))));

        mockMvc.perform(get("/api/v1/owner/orders?status=PAID").header("Authorization", OWNER_AUTH))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/owner/orders?status=PENDING_PAYMENT")
                        .header("Authorization", OWNER_AUTH))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_ORDER_STATUS"));

        assertThat(pending.get("status").asText()).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void malformedJsonAndUnsupportedOutcomeAreRejected() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-malformed-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));

        JsonNode order = createOrder("key-bad-outcome1", "Alex", "cookie", 1);
        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", order.get("id").asText())
                        .header("Idempotency-Key", "pay-malformed-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"REFUND\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", order.get("id").asText())
                        .header("Idempotency-Key", "short")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IDEMPOTENCY_KEY"));
    }

    @Test
    void unknownRouteReturnsJsonNotFound() throws Exception {
        mockMvc.perform(get("/api/v1/does-not-exist"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void rootServesLocalDemoConsoleAndApiRemainsJson() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type",
                        org.hamcrest.Matchers.containsString("text/html")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .content().string(org.hamcrest.Matchers.containsString(
                                "Coffee Shop API")));
    }

    @Test
    void requestValidationCoversEmptyItemsMissingNameAndNameLengthBoundary() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-empty-items1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerName\":\"Alex\",\"items\":[]}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-missing-name1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"itemId\":\"cookie\",\"quantity\":1}]}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        String name81 = "n".repeat(81);
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-name-too-long")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerName\":\"" + name81
                                + "\",\"items\":[{\"itemId\":\"cookie\",\"quantity\":1}]}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // Exactly 80 characters is the inclusive upper bound from the contract.
        String name80 = "n".repeat(80);
        JsonNode accepted = createOrder("key-name-max-80", name80, "cookie", 1);
        assertThat(accepted.get("customerName").asText()).isEqualTo(name80);
        assertThat(orderCount()).isEqualTo(1);
    }

    @Test
    void duplicateItemLinesAreRejectedWithStableCode() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-dup-item-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"Alex","items":[
                                  {"itemId":"cookie","quantity":1},
                                  {"itemId":"cookie","quantity":2}
                                ]}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("DUPLICATE_ITEM"))
                .andExpect(jsonPath("$.details.itemId").value("cookie"));
        assertThat(orderCount()).isZero();
    }

    @Test
    void nonJsonContentTypeAndNonIntegerQuantityAreRejected() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-wrong-ctype")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("customerName=Alex"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        // 2.5 must not be silently truncated to 2 (accept-float-as-int is disabled).
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-float-qty-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"Alex","items":[{"itemId":"cookie","quantity":2.5}]}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));

        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-string-qty1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"Alex","items":[{"itemId":"cookie","quantity":"two"}]}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));

        assertThat(orderCount()).isZero();
    }

    @Test
    void outOfStockItemIsUnavailableInMenuAndCannotBeOrdered() throws Exception {
        jdbc.update("UPDATE products SET stock = 0 WHERE id = 'cookie'");

        mockMvc.perform(get("/api/v1/menu"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[2].id").value("cookie"))
                .andExpect(jsonPath("$.items[2].availableStock").value(0))
                .andExpect(jsonPath("$.items[2].available").value(false));

        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-out-of-stock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"Alex","items":[{"itemId":"cookie","quantity":1}]}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"))
                .andExpect(jsonPath("$.message").value("Requested quantity is not available."));
        assertThat(orderCount()).isZero();
    }

    @Test
    void deactivatedItemBlocksApprovalWithoutSideEffectsAndAllowsRetry() throws Exception {
        JsonNode order = createOrder("key-deactivate01", "Alex", "croissant", 1);
        String orderId = order.get("id").asText();
        jdbc.update("UPDATE products SET active = FALSE WHERE id = 'croissant'");

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-deactivate-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ITEM_UNAVAILABLE"));

        assertThat(stockOf("croissant")).isEqualTo(8);
        assertThat(receiptCount()).isZero();
        mockMvc.perform(get("/api/v1/orders/{id}", orderId))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));

        // The failed attempt was not cached under the key: after reactivation the
        // same key may still succeed.
        jdbc.update("UPDATE products SET active = TRUE WHERE id = 'croissant'");
        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-deactivate-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("APPROVED"));
        assertThat(stockOf("croissant")).isEqualTo(7);
    }

    @Test
    void multiLineApprovalRollsBackWithoutPartialDeduction() throws Exception {
        JsonNode order = createOrder("key-multiline-01", "Alex", "cappuccino", 2, "croissant", 3);
        jdbc.update("UPDATE products SET stock = 2 WHERE id = 'croissant'");

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", order.get("id").asText())
                        .header("Idempotency-Key", "pay-multiline-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));

        assertThat(stockOf("cappuccino")).as("no partial deduction across lines").isEqualTo(10);
        assertThat(stockOf("croissant")).isEqualTo(2);
        assertThat(receiptCount()).isZero();
        mockMvc.perform(get("/api/v1/orders/{id}", order.get("id").asText()))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));
    }

    @Test
    void sameDeclineKeyReplaysIdenticalResponseAndSingleAttempt() throws Exception {
        JsonNode order = createOrder("key-decline-rep1", "Alex", "cookie", 1);
        String orderId = order.get("id").asText();
        String body = "{\"outcome\":\"DECLINE\"}";

        MvcResult first = mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-decline-rep1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult second = mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", "pay-decline-rep1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();

        assertThat(second.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());
        assertThat(paymentAttemptCount()).isEqualTo(1);
        assertThat(stockOf("cookie")).isEqualTo(12);
    }

    @Test
    void paymentRequestValidationRejectsMissingOutcomeAndEmptyBody() throws Exception {
        JsonNode order = createOrder("key-pay-val-001", "Alex", "cookie", 1);

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", order.get("id").asText())
                        .header("Idempotency-Key", "pay-val-missing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", order.get("id").asText())
                        .header("Idempotency-Key", "pay-val-empty01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void createIdempotencyIgnoresItemOrderingAndNameWhitespace() throws Exception {
        String firstBody = """
                {"customerName":"Alex","items":[
                  {"itemId":"cappuccino","quantity":2},
                  {"itemId":"croissant","quantity":1}
                ]}
                """;
        String reorderedBody = """
                {"customerName":"  Alex  ","items":[
                  {"itemId":"croissant","quantity":1},
                  {"itemId":"cappuccino","quantity":2}
                ]}
                """;

        MvcResult first = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-canonical-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstBody))
                .andExpect(status().isCreated())
                .andReturn();
        MvcResult reordered = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "key-canonical-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reorderedBody))
                .andExpect(status().isCreated())
                .andReturn();

        assertThat(reordered.getResponse().getContentAsString())
                .as("semantically identical payload must replay the original 201 response")
                .isEqualTo(first.getResponse().getContentAsString());
        assertThat(orderCount()).isEqualTo(1);
        assertThat(objectMapper.readTree(first.getResponse().getContentAsString())
                .get("customerName").asText()).isEqualTo("Alex");
    }

    private JsonNode createOrder(String key, String customerName, String itemId, int quantity, Object... more) throws Exception {
        StringBuilder items = new StringBuilder();
        items.append("{\"itemId\":\"").append(itemId).append("\",\"quantity\":").append(quantity).append("}");
        for (int i = 0; i < more.length; i += 2) {
            items.append(",{\"itemId\":\"").append(more[i]).append("\",\"quantity\":")
                    .append(more[i + 1]).append("}");
        }
        String body = "{\"customerName\":\"" + customerName + "\",\"items\":[" + items + "]}";
        MvcResult result = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private void pay(String orderId, String key) throws Exception {
        mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"APPROVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("APPROVED"));
    }

    private int stockOf(String itemId) {
        Integer stock = jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, itemId);
        return stock == null ? -1 : stock;
    }

    private int orderCount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        return count == null ? -1 : count;
    }

    private int receiptCount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM receipts", Integer.class);
        return count == null ? -1 : count;
    }

    private int paymentAttemptCount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM payment_attempts", Integer.class);
        return count == null ? -1 : count;
    }
}
