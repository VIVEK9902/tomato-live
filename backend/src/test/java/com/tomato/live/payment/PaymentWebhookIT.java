package com.tomato.live.payment;

import com.tomato.live.SharedContainers;
import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.service.ActorProvisioningService;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedActor;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedBatch;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.auth.service.JwtTokenService;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.dto.CreateOrderRequest;
import com.tomato.live.order.dto.OrderResponse;
import com.tomato.live.order.dto.UpdateOrderStatusRequest;
import com.tomato.live.order.service.OrderService;
import com.tomato.live.payment.service.PaymentWebhookService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "tomato.eval.enabled=true",
        "tomato.dispatch.enabled=false",
        "spring.datasource.hikari.connection-timeout=15000"
})
@AutoConfigureMockMvc
class PaymentWebhookIT {

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        SharedContainers.registerProperties(registry);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ActorProvisioningService actorProvisioningService;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentWebhookService paymentWebhookService;

    private ProvisionedActor customer;
    private ProvisionedActor restaurant;
    private AuthenticatedActor customerActor;
    private AuthenticatedActor restaurantActor;
    private String restaurantToken;

    @BeforeEach
    void setUp() {
        SharedContainers.resetDatabase(jdbcTemplate);
        ProvisionedBatch batch = actorProvisioningService.provisionEvaluationBatch(1, 1, 1, 16.5062, 80.6480, 2);
        customer = batch.customers().get(0);
        restaurant = batch.restaurants().get(0);
        customerActor = new AuthenticatedActor(customer.id(), ActorRole.CUSTOMER, customer.displayName(), null);
        restaurantActor = new AuthenticatedActor(restaurant.id(), ActorRole.RESTAURANT, restaurant.displayName(), null);
        restaurantToken = jwtTokenService.issueToken(restaurant.id(), ActorRole.RESTAURANT);
    }

    @Test
    void paysOrderLeavesStatusPlacedGatesAcceptAndBlocksReplays() throws Exception {
        OrderResponse order = orderService.createOrder(
                customerActor,
                "pay-happy-1",
                new CreateOrderRequest(restaurant.id().toString(), new BigDecimal("250.00"), null)
        );
        UUID orderId = UUID.fromString(order.id());

        // Restaurant accept before payment fails
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REQUIRED"));

        // Valid signed malformed JSON -> 400 INVALID_JSON
        byte[] malformed = "{bad-json".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(Instant.now().getEpochSecond(), malformed))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(malformed))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_JSON"));

        // Incorrect amount must NOT poison future valid payment
        byte[] wrongAmount = eventJson("evt_wrong_amt", orderId, "249.99");
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(Instant.now().getEpochSecond(), wrongAmount))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(wrongAmount))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("AMOUNT_MISMATCH"));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM payment_events", Integer.class)).isZero();

        // Unknown order -> 404
        byte[] unknownOrder = eventJson("evt_unknown", UUID.randomUUID(), "250.00");
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(Instant.now().getEpochSecond(), unknownOrder))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unknownOrder))
                .andExpect(status().isNotFound());

        // Valid payment succeeds; status remains PLACED
        byte[] validBody = eventJson("evt_valid_1", orderId, "250.00");
        long ts1 = Instant.now().getEpochSecond();
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(ts1, validBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.received").value(true))
                .andExpect(jsonPath("$.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.payment_status").value("PAID"));

        assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId))
                .isEqualTo("PLACED");
        Timestamp originalPaidAt = jdbcTemplate.queryForObject(
                "SELECT paid_at FROM orders WHERE id = ?",
                Timestamp.class,
                orderId
        );
        assertThat(originalPaidAt).isNotNull();

        // Replay identical event -> 409 PAYMENT_REPLAY, paid_at unchanged
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(ts1, validBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REPLAY"));

        // Replay with fresh timestamp -> 409 PAYMENT_REPLAY
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(ts1 + 5, validBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REPLAY"));

        // Different event ID for already-paid order -> 409 ALREADY_PAID
        byte[] secondEvt = eventJson("evt_valid_2", orderId, "250.00");
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(Instant.now().getEpochSecond(), secondEvt))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(secondEvt))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ALREADY_PAID"));

        // Same event ID reused on a second order -> 409 PAYMENT_REPLAY, second order stays unpaid
        OrderResponse secondOrder = orderService.createOrder(
                customerActor,
                "pay-happy-2",
                new CreateOrderRequest(restaurant.id().toString(), new BigDecimal("250.00"), null)
        );
        UUID secondOrderId = UUID.fromString(secondOrder.id());
        byte[] crossOrder = eventJson("evt_valid_1", secondOrderId, "250.00");
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(Instant.now().getEpochSecond(), crossOrder))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(crossOrder))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_REPLAY"));
        assertThat(jdbcTemplate.queryForObject("SELECT paid_at FROM orders WHERE id = ?", Timestamp.class, secondOrderId))
                .isNull();

        Timestamp paidAtAfterReplays = jdbcTemplate.queryForObject(
                "SELECT paid_at FROM orders WHERE id = ?",
                Timestamp.class,
                orderId
        );
        assertThat(paidAtAfterReplays).isEqualTo(originalPaidAt);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM payment_events", Integer.class)).isEqualTo(1);

        // Restaurant acceptance now succeeds!
        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.payment_status").value("PAID"));
    }

    @Test
    void handles20ConcurrentIdenticalWebhooksWithExactlyOneSuccess() throws Exception {
        OrderResponse order = orderService.createOrder(
                customerActor,
                "pay-conc-20",
                new CreateOrderRequest(restaurant.id().toString(), new BigDecimal("199.50"), null)
        );
        UUID orderId = UUID.fromString(order.id());
        byte[] body = eventJson("evt_concurrent_20", orderId, "199.50");
        String header = sign(Instant.now().getEpochSecond(), body);

        int threads = 20;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        paymentWebhookService.processWebhook(header, body);
                        return "OK";
                    } catch (ApiException ex) {
                        return ex.getCode();
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int okCount = 0;
            int replayCount = 0;
            for (Future<String> f : futures) {
                String res = f.get(15, TimeUnit.SECONDS);
                if ("OK".equals(res)) okCount++;
                else if ("PAYMENT_REPLAY".equals(res)) replayCount++;
                else throw new AssertionError("Unexpected result: " + res);
            }
            assertThat(okCount).isEqualTo(1);
            assertThat(replayCount).isEqualTo(threads - 1);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM payment_events", Integer.class)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rejectsPaymentForCancelledOrderAndSerializesRacesLegally() throws Exception {
        // Cancelled before payment -> 409 ORDER_CANCELLED
        OrderResponse preCancelled = orderService.createOrder(
                customerActor,
                "pay-cancelled",
                new CreateOrderRequest(restaurant.id().toString(), new BigDecimal("120.00"), null)
        );
        orderService.updateStatus(customerActor, UUID.fromString(preCancelled.id()), new UpdateOrderStatusRequest("CANCELLED", "nope"));
        byte[] cancelBody = eventJson("evt_cancelled", UUID.fromString(preCancelled.id()), "120.00");
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sign(Instant.now().getEpochSecond(), cancelBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(cancelBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ORDER_CANCELLED"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT paid_at FROM orders WHERE id = ?",
                Timestamp.class,
                UUID.fromString(preCancelled.id())
        )).isNull();

        // Race: payment vs cancellation
        OrderResponse raceCancel = orderService.createOrder(
                customerActor,
                "pay-race-cancel",
                new CreateOrderRequest(restaurant.id().toString(), new BigDecimal("150.00"), null)
        );
        UUID raceCancelId = UUID.fromString(raceCancel.id());
        byte[] rcBody = eventJson("evt_race_cancel", raceCancelId, "150.00");
        String rcSig = sign(Instant.now().getEpochSecond(), rcBody);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            Future<String> payF = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                try {
                    paymentWebhookService.processWebhook(rcSig, rcBody);
                    return "PAID";
                } catch (ApiException ex) {
                    return ex.getCode();
                }
            });
            Future<String> cancelF = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                try {
                    return orderService.updateStatus(customerActor, raceCancelId, new UpdateOrderStatusRequest("CANCELLED", "race")).status();
                } catch (ApiException ex) {
                    return ex.getCode();
                }
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            String payOutcome = payF.get(10, TimeUnit.SECONDS);
            String cancelOutcome = cancelF.get(10, TimeUnit.SECONDS);

            String finalStatus = jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, raceCancelId);
            assertThat(finalStatus).isEqualTo("CANCELLED");
            assertThat(cancelOutcome).isEqualTo("CANCELLED");
            int eventCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM payment_events WHERE order_id = ?",
                    Integer.class,
                    raceCancelId
            );
            if ("PAID".equals(payOutcome)) {
                // Payment committed first -> evidence preserved even after subsequent cancel.
                assertThat(eventCount).isEqualTo(1);
            } else {
                assertThat(payOutcome).isEqualTo("ORDER_CANCELLED");
                assertThat(eventCount).isZero();
            }

            // Race: payment vs restaurant acceptance
            OrderResponse raceAccept = orderService.createOrder(
                    customerActor,
                    "pay-race-accept",
                    new CreateOrderRequest(restaurant.id().toString(), new BigDecimal("175.00"), null)
            );
            UUID raceAcceptId = UUID.fromString(raceAccept.id());
            byte[] raBody = eventJson("evt_race_accept", raceAcceptId, "175.00");
            String raSig = sign(Instant.now().getEpochSecond(), raBody);

            CountDownLatch ready2 = new CountDownLatch(2);
            CountDownLatch start2 = new CountDownLatch(1);
            Future<String> pay2F = pool.submit(() -> {
                ready2.countDown();
                start2.await(5, TimeUnit.SECONDS);
                paymentWebhookService.processWebhook(raSig, raBody);
                return "PAID";
            });
            Future<String> accept2F = pool.submit(() -> {
                ready2.countDown();
                start2.await(5, TimeUnit.SECONDS);
                try {
                    return orderService.updateStatus(restaurantActor, raceAcceptId, new UpdateOrderStatusRequest("ACCEPTED", null)).status();
                } catch (ApiException ex) {
                    return ex.getCode();
                }
            });
            assertThat(ready2.await(5, TimeUnit.SECONDS)).isTrue();
            start2.countDown();
            assertThat(pay2F.get(10, TimeUnit.SECONDS)).isEqualTo("PAID");
            String accept2Outcome = accept2F.get(10, TimeUnit.SECONDS);
            assertThat(List.of("ACCEPTED", "PAYMENT_REQUIRED")).contains(accept2Outcome);
            if ("ACCEPTED".equals(accept2Outcome)) {
                Timestamp paidAt = jdbcTemplate.queryForObject("SELECT paid_at FROM orders WHERE id = ?", Timestamp.class, raceAcceptId);
                assertThat(paidAt).isNotNull();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static byte[] eventJson(String eventId, UUID orderId, String amount) {
        return """
                {"id":"%s","type":"payment.succeeded","data":{"order_id":"%s","amount":%s}}
                """.formatted(eventId, orderId, amount).trim().getBytes(StandardCharsets.UTF_8);
    }

    private static String sign(long ts, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SharedContainers.testWebhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(String.valueOf(ts).getBytes(StandardCharsets.US_ASCII));
            mac.update((byte) '.');
            mac.update(body);
            return "t=" + ts + ",v1=" + HexFormat.of().formatHex(mac.doFinal());
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }
}
