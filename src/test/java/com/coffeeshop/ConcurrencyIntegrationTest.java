package com.coffeeshop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
        "spring.datasource.url=jdbc:h2:mem:coffeeshop-concurrency-tests;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"
})
class ConcurrencyIntegrationTest {

    private static final String REFERENCE_BODY = """
            {"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":2},{"itemId":"croissant","quantity":1}]}
            """;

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
    void concurrentCreatesWithSameIdempotencyKeyPersistExactlyOneOrder() throws Exception {
        int threads = 8;
        List<Callable<MvcResult>> calls = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            calls.add(() -> mockMvc.perform(post("/api/v1/orders")
                            .header("Idempotency-Key", "key-race-create-01")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(REFERENCE_BODY))
                    .andReturn());
        }

        List<MvcResult> results = runConcurrently(calls);

        Set<String> bodies = new HashSet<>();
        Set<String> orderIds = new HashSet<>();
        for (MvcResult result : results) {
            assertThat(result.getResponse().getStatus())
                    .as("every identical retry must replay the original 201 response")
                    .isEqualTo(201);
            String body = result.getResponse().getContentAsString();
            bodies.add(body);
            orderIds.add(objectMapper.readTree(body).get("id").asText());
        }
        assertThat(bodies).hasSize(1);
        assertThat(orderIds).hasSize(1);
        assertThat(count("SELECT COUNT(*) FROM orders")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT next_value FROM order_sequence WHERE id = 1", Long.class))
                .isEqualTo(1002L);
    }

    @Test
    void concurrentCreatesWithSameKeyButDifferentPayloadYieldOneWinnerAndConflicts() throws Exception {
        int threads = 6;
        List<Callable<MvcResult>> calls = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String body = """
                    {"customerName":"Alex","items":[{"itemId":"cookie","quantity":%d}]}
                    """.formatted(i + 1);
            calls.add(() -> mockMvc.perform(post("/api/v1/orders")
                            .header("Idempotency-Key", "key-race-conflict")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andReturn());
        }

        List<MvcResult> results = runConcurrently(calls);

        long created = results.stream().filter(r -> r.getResponse().getStatus() == 201).count();
        long conflicts = results.stream().filter(r -> r.getResponse().getStatus() == 409).count();
        assertThat(created).isEqualTo(1);
        assertThat(conflicts).isEqualTo(threads - 1);
        assertThat(count("SELECT COUNT(*) FROM orders")).isEqualTo(1);
    }

    @Test
    void lastItemRaceAllowsAtMostOneContestedPurchase() throws Exception {
        // Create eight pending orders while stock is still 10, then drop stock to 1.
        List<String> orderIds = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            orderIds.add(createOrder("key-race-stock-%02d".formatted(i)));
        }
        jdbc.update("UPDATE products SET stock = 1 WHERE id = 'cappuccino'");

        List<Callable<MvcResult>> calls = new ArrayList<>();
        for (int i = 0; i < orderIds.size(); i++) {
            String orderId = orderIds.get(i);
            String payKey = "pay-race-stock-%02d".formatted(i);
            calls.add(() -> mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                            .header("Idempotency-Key", payKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"APPROVE\"}"))
                    .andReturn());
        }

        List<MvcResult> results = runConcurrently(calls);

        long approved = 0;
        long rejected = 0;
        for (MvcResult result : results) {
            int status = result.getResponse().getStatus();
            if (status == 200) {
                JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
                assertThat(body.get("outcome").asText()).isEqualTo("APPROVED");
                approved++;
            } else {
                assertThat(status).isEqualTo(409);
                assertThat(objectMapper.readTree(result.getResponse().getContentAsString())
                        .get("code").asText()).isEqualTo("INSUFFICIENT_STOCK");
                rejected++;
            }
        }
        assertThat(approved).isEqualTo(1);
        assertThat(rejected).isEqualTo(7);

        assertThat(stockOf()).isEqualTo(0);
        assertThat(count("SELECT COUNT(*) FROM receipts")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM orders WHERE status = 'PAID'")).isEqualTo(1);
    }

    @Test
    void concurrentApprovalsAcrossOrdersNeverDriveStockNegative() throws Exception {
        // Each order needs 2 cappuccinos. Stock is 5 after lowering it: at most 2 may succeed.
        List<String> orderIds = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            orderIds.add(createOrder("key-race-multi-%02d".formatted(i), 2));
        }
        jdbc.update("UPDATE products SET stock = 5 WHERE id = 'cappuccino'");

        List<Callable<MvcResult>> calls = new ArrayList<>();
        for (int i = 0; i < orderIds.size(); i++) {
            String orderId = orderIds.get(i);
            String payKey = "pay-race-multi-%02d".formatted(i);
            calls.add(() -> mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                            .header("Idempotency-Key", payKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"APPROVE\"}"))
                    .andReturn());
        }

        List<MvcResult> results = runConcurrently(calls);

        long approved = results.stream()
                .filter(r -> r.getResponse().getStatus() == 200)
                .count();
        long rejected = results.stream()
                .filter(r -> r.getResponse().getStatus() == 409)
                .count();
        assertThat(approved).isEqualTo(2);
        assertThat(rejected).isEqualTo(4);
        assertThat(stockOf()).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM receipts")).isEqualTo(2);
    }

    @Test
    void concurrentPaymentRetriesWithSameKeyDeductStockOnce() throws Exception {
        String orderId = createOrder("key-race-payretry", 2);

        int threads = 8;
        List<Callable<MvcResult>> calls = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            calls.add(() -> mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                            .header("Idempotency-Key", "pay-race-retry-01")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"APPROVE\"}"))
                    .andReturn());
        }

        List<MvcResult> results = runConcurrently(calls);

        for (MvcResult result : results) {
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
            assertThat(body.get("outcome").asText()).isEqualTo("APPROVED");
            assertThat(body.get("order").get("status").asText()).isEqualTo("PAID");
        }
        // 10 - 2 = 8: deducted exactly once, and only one receipt exists.
        assertThat(stockOf()).isEqualTo(8);
        assertThat(count("SELECT COUNT(*) FROM receipts")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM payment_attempts")).isEqualTo(1);
    }

    @Test
    void concurrentOrdersAlwaysReceiveDistinctSequentialOrderNumbers() throws Exception {
        int threads = 10;
        List<Callable<MvcResult>> calls = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String key = "key-race-seq-%02d".formatted(i);
            String body = """
                    {"customerName":"Guest%d","items":[{"itemId":"cookie","quantity":1}]}
                    """.formatted(i);
            calls.add(() -> mockMvc.perform(post("/api/v1/orders")
                            .header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andReturn());
        }

        List<MvcResult> results = runConcurrently(calls);

        Set<String> numbers = new HashSet<>();
        for (MvcResult result : results) {
            assertThat(result.getResponse().getStatus()).isEqualTo(201);
            numbers.add(objectMapper.readTree(result.getResponse().getContentAsString())
                    .get("orderNumber").asText());
        }
        assertThat(numbers).hasSize(threads);
        assertThat(numbers).contains("C-1001", "C-1010");
    }

    @Test
    void concurrentApprovalsWithDifferentKeysOnSameOrderDeductStockOnce() throws Exception {
        String orderId = createOrder("key-race-diffkeys", 3);

        int threads = 8;
        List<Callable<MvcResult>> calls = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String payKey = "pay-race-diffkey-%02d".formatted(i);
            calls.add(() -> mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                            .header("Idempotency-Key", payKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"APPROVE\"}"))
                    .andReturn());
        }

        List<MvcResult> results = runConcurrently(calls);

        for (MvcResult result : results) {
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
            assertThat(body.get("outcome").asText()).isEqualTo("APPROVED");
            assertThat(body.get("order").get("status").asText()).isEqualTo("PAID");
        }
        // 10 - 3 = 7: deducted exactly once although every request used a distinct key.
        assertThat(stockOf()).isEqualTo(7);
        assertThat(count("SELECT COUNT(*) FROM receipts")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM orders WHERE status = 'PAID'")).isEqualTo(1);
    }

    @Test
    void concurrentApproveAndDeclineOnSameOrderNeverLeavesInconsistentState() throws Exception {
        String orderId = createOrder("key-race-mixed", 2);

        int threads = 8;
        List<Callable<MvcResult>> calls = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            boolean approve = i % 2 == 0;
            String payKey = "pay-race-mixed-%02d".formatted(i);
            String outcome = approve ? "APPROVE" : "DECLINE";
            calls.add(() -> mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                            .header("Idempotency-Key", payKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"" + outcome + "\"}"))
                    .andReturn());
        }

        List<MvcResult> results = runConcurrently(calls);

        for (MvcResult result : results) {
            int status = result.getResponse().getStatus();
            // 200 = outcome applied or safely replayed; 409 = DECLINE after the order
            // was already PAID. Nothing else is acceptable.
            assertThat(status).isIn(200, 409);
            if (status == 409) {
                assertThat(objectMapper.readTree(result.getResponse().getContentAsString())
                        .get("code").asText()).isEqualTo("ORDER_ALREADY_PAID");
            }
        }

        // At least one APPROVE was issued; because all operations serialise on the order
        // row, the order must end PAID with a single deduction and a single receipt.
        assertThat(stockOf()).isEqualTo(8);
        assertThat(count("SELECT COUNT(*) FROM receipts")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM orders WHERE status = 'PAID'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM payment_attempts WHERE outcome = 'APPROVED'")).isEqualTo(1);
    }

    @Test
    void concurrentMultiItemApprovalsDoNotDeadlockWhenCartOrderDiffers() throws Exception {
        // Half the orders list cappuccino first, half croissant first. Approvals lock
        // product rows in sorted itemId order, so mixed cart orderings must not deadlock.
        int perSide = 4;
        List<String> orderIds = new ArrayList<>();
        for (int i = 0; i < perSide * 2; i++) {
            String items = i % 2 == 0
                    ? "[{\"itemId\":\"cappuccino\",\"quantity\":1},{\"itemId\":\"croissant\",\"quantity\":1}]"
                    : "[{\"itemId\":\"croissant\",\"quantity\":1},{\"itemId\":\"cappuccino\",\"quantity\":1}]";
            String body = "{\"customerName\":\"Race%d\",\"items\":%s}".formatted(i, items);
            MvcResult result = mockMvc.perform(post("/api/v1/orders")
                            .header("Idempotency-Key", "key-race-deadlock-%02d".formatted(i))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andReturn();
            assertThat(result.getResponse().getStatus()).isEqualTo(201);
            orderIds.add(objectMapper.readTree(result.getResponse().getContentAsString())
                    .get("id").asText());
        }
        // Stock 8 croissants and 10 cappuccinos: 8 orders x 1 each -> all 8 would fit
        // croissant-wise only if stock were 8; leave it at 8 so every approval succeeds
        // and the test purely probes lock ordering, not stock exhaustion.

        List<Callable<MvcResult>> calls = new ArrayList<>();
        for (int i = 0; i < orderIds.size(); i++) {
            String orderId = orderIds.get(i);
            String payKey = "pay-race-deadlock-%02d".formatted(i);
            calls.add(() -> mockMvc.perform(post("/api/v1/orders/{id}/payments/mock", orderId)
                            .header("Idempotency-Key", payKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"APPROVE\"}"))
                    .andReturn());
        }

        List<MvcResult> results = runConcurrently(calls);

        for (MvcResult result : results) {
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
        }
        assertThat(count("SELECT COUNT(*) FROM receipts")).isEqualTo(perSide * 2);
        assertThat(jdbc.queryForObject("SELECT stock FROM products WHERE id = 'cappuccino'", Integer.class))
                .isEqualTo(10 - perSide * 2);
        assertThat(jdbc.queryForObject("SELECT stock FROM products WHERE id = 'croissant'", Integer.class))
                .isEqualTo(8 - perSide * 2);
    }

    private String createOrder(String key) throws Exception {
        return createOrder(key, 1);
    }

    private String createOrder(String key, int cappuccinoQuantity) throws Exception {
        String body = """
                {"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":%d}]}
                """.formatted(cappuccinoQuantity);
        MvcResult result = mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private List<MvcResult> runConcurrently(List<Callable<MvcResult>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            CountDownLatch ready = new CountDownLatch(calls.size());
            CountDownLatch start = new CountDownLatch(1);
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (Callable<MvcResult> call : calls) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    return call.call();
                }));
            }
            ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private int stockOf() {
        Integer stock = jdbc.queryForObject(
                "SELECT stock FROM products WHERE id = 'cappuccino'", Integer.class);
        return stock == null ? -1 : stock;
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? -1 : value;
    }
}
