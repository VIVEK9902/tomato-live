package com.tomato.live.support.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.order.model.Order;
import com.tomato.live.order.model.OrderStatus;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.support.config.AiProperties;
import com.tomato.live.support.model.DelayAssessment;
import com.tomato.live.support.model.DelayReason;
import com.tomato.live.support.model.OrderDelayEvidence;
import com.tomato.live.support.service.OrderSupportSnapshotService.SupportSnapshot;
import com.tomato.live.tracking.model.EtaResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SupportToolAndGroundingTest {

    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");

    private final SupportToolExecutor executor = new SupportToolExecutor(new ObjectMapper());
    private final GroundedAnswerService answers = new GroundedAnswerService();

    @Test
    void validatesToolNamesAndArgumentsStrictly() {
        UUID orderId = UUID.randomUUID();
        UUID otherOrderId = UUID.randomUUID();

        assertThat(executor.isValidToolCall("get_order_status", "{}", orderId)).isTrue();
        assertThat(executor.isValidToolCall("get_delivery_eta", "", orderId)).isTrue();
        assertThat(executor.isValidToolCall("classify_delay", "{\"order_id\":\"" + orderId + "\"}", orderId)).isTrue();

        assertThat(executor.isValidToolCall("delete_order", "{}", orderId)).isFalse();
        assertThat(executor.isValidToolCall("get_order_status", "{\"order_id\":\"" + otherOrderId + "\"}", orderId)).isFalse();
        assertThat(executor.isValidToolCall("get_order_status", "{\"customer_id\":\"abc\"}", orderId)).isFalse();
        assertThat(executor.isValidToolCall("get_order_status", "{not-json", orderId)).isFalse();
        assertThat(executor.isValidToolCall("get_order_status", "[]", orderId)).isFalse();
    }

    @Test
    void groundsAnswersAcrossStatesWithoutFabricatingEtaOrCauses() {
        UUID riderId = UUID.randomUUID();
        RiderLocationSnapshot online = new RiderLocationSnapshot(riderId, 16.5, 80.6, NOW, true);
        RiderLocationSnapshot offline = new RiderLocationSnapshot(riderId, 16.5, 80.6, NOW.minusSeconds(120), false);

        assertThat(answers.render("get_order_status", snap(OrderStatus.PLACED, null, null, null, false, EtaResult.unavailable("ORDER_NOT_ACCEPTED"), DelayReason.PAYMENT_PENDING, false)))
                .contains("waiting for payment confirmation");
        assertThat(answers.render("get_order_status", snap(OrderStatus.PLACED, NOW, null, null, false, EtaResult.unavailable("ORDER_NOT_ACCEPTED"), DelayReason.ON_TIME, false)))
                .contains("payment has been confirmed").contains("not accepted");
        assertThat(answers.render("get_order_status", snap(OrderStatus.ACCEPTED, NOW, null, null, false, EtaResult.unavailable("PREPARING"), DelayReason.ON_TIME, false)))
                .contains("preparing your food");
        assertThat(answers.render("get_order_status", snap(OrderStatus.READY, NOW, null, null, false, EtaResult.unavailable("AWAITING_RIDER"), DelayReason.ON_TIME, false)))
                .contains("looking for an available delivery rider");
        assertThat(answers.render("get_delivery_eta", snap(OrderStatus.PICKED_UP, NOW, riderId, online, false, new EtaResult(540L, true, NOW.plusSeconds(540), null), DelayReason.ON_TIME, false)))
                .contains("9 minutes");
        assertThat(answers.render("get_delivery_eta", snap(OrderStatus.PICKED_UP, NOW, riderId, offline, false, EtaResult.unavailable("RIDER_LOCATION_STALE"), DelayReason.RIDER_OFFLINE, true)))
                .contains("temporarily unavailable").doesNotContain("minutes");
        assertThat(answers.render("get_delivery_eta", snap(OrderStatus.PICKED_UP, NOW, riderId, null, true, EtaResult.unavailable("LOCATION_UNAVAILABLE"), DelayReason.UNKNOWN, false)))
                .contains("temporarily unavailable").doesNotContain("minutes");
        assertThat(answers.render("get_order_status", snap(OrderStatus.DELIVERED, NOW, riderId, null, false, EtaResult.delivered(NOW), DelayReason.DELIVERED, false)))
                .contains("delivered");
        assertThat(answers.render("get_order_status", snap(OrderStatus.CANCELLED, NOW, null, null, false, EtaResult.unavailable("ORDER_CANCELLED"), DelayReason.CANCELLED, false)))
                .contains("cancelled");
        assertThat(answers.render("classify_delay", snap(OrderStatus.READY, NOW, null, null, false, EtaResult.unavailable("AWAITING_RIDER"), DelayReason.OFFER_TIMEOUT, true)))
                .contains("expired");
    }

    @Test
    void normalizesGroqUrlWithoutDuplicatingPathAndValidatesBounds() {
        AiProperties p1 = new AiProperties(true, "groq", "https://api.groq.com/openai/v1/", "openai/gpt-oss-20b", "k",
                3000, 10000, 512, 2, true, 8, 80, 10, 3, 30);
        p1.validate();
        assertThat(p1.normalizedChatCompletionsUrl()).isEqualTo("https://api.groq.com/openai/v1/chat/completions");

        AiProperties p2 = new AiProperties(true, "groq", "https://api.groq.com/openai/v1/chat/completions", "openai/gpt-oss-20b", "k",
                3000, 10000, 512, 2, true, 8, 80, 10, 3, 30);
        assertThat(p2.normalizedChatCompletionsUrl()).isEqualTo("https://api.groq.com/openai/v1/chat/completions");

        assertThatThrownBy(() -> new AiProperties(true, "groq", "ftp://bad", "m", "k",
                3000, 10000, 512, 2, true, 8, 80, 10, 3, 30).validate())
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new AiProperties(true, "groq", "https://api.groq.com/openai/v1", "m", "k",
                3000, 10000, 512, 5, true, 8, 80, 10, 3, 30).validate())
                .isInstanceOf(IllegalStateException.class);
    }

    private SupportSnapshot snap(
            OrderStatus status, Instant paidAt, UUID riderId, RiderLocationSnapshot loc,
            boolean storeUnavailable, EtaResult eta, DelayReason reason, boolean delayed
    ) {
        Order o = new Order(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), riderId,
                status, new BigDecimal("250.00"), paidAt,
                16.5062, 80.6480, 16.5332, 80.6480,
                NOW.minusSeconds(300), NOW, paidAt, NOW, status == OrderStatus.PICKED_UP ? NOW : null,
                status == OrderStatus.DELIVERED ? NOW : null,
                status == OrderStatus.CANCELLED ? NOW : null, null, 2L
        );
        DelayAssessment delay = new DelayAssessment(reason, delayed, 180L, 120L, "evidence", NOW);
        return new SupportSnapshot(o, OrderDelayEvidence.empty(), loc, storeUnavailable, eta, delay, NOW);
    }
}
