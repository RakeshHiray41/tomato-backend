package com.tomato.tomato_backend.service;

import com.tomato.tomato_backend.entity.*;
import com.tomato.tomato_backend.repository.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.json.JsonParserFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PaymentService {
    private final OrderRepository orders;
    private final PaymentEventRepository events;
    private final String secret;

    public PaymentService(OrderRepository orders, PaymentEventRepository events,
                          @Value("${app.webhook-secret}") String secret) {
        this.orders = orders;
        this.events = events;
        this.secret = secret;
    }

    @Transactional
    public String handle(String signature, byte[] body) {
        verify(signature, body);

        String eventId;
        UUID orderId;
        long amount;
        try {
            var json = JsonParserFactory.getJsonParser().parseMap(new String(body, StandardCharsets.UTF_8));
            if (!"payment.succeeded".equals(json.get("type"))) return "ignored";
            eventId = (String) json.get("id");
            var data = (Map<?, ?>) json.get("data");
            orderId = UUID.fromString((String) data.get("order_id"));
            amount = new java.math.BigDecimal(data.get("amount").toString()).longValueExact();
            Objects.requireNonNull(eventId);
        } catch (Exception e) {
            throw error(HttpStatus.BAD_REQUEST, "Invalid payload");
        }

        // row lock: parallel deliveries for one order run one by one
        Order order = orders.lockById(orderId).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Order not found"));
        if (events.existsById(eventId)) return "duplicate";
        if (amount != order.total) throw error(HttpStatus.BAD_REQUEST, "Amount mismatch");
        if (order.status == OrderStatus.CANCELLED) throw error(HttpStatus.CONFLICT, "Order is cancelled");

        PaymentEvent event = new PaymentEvent();
        event.id = eventId;
        event.orderId = orderId;
        events.save(event);
        order.paid = true;
        return "processed";
    }

    private void verify(String header, byte[] body) {
        try {
            Map<String, String> parts = new HashMap<>();
            for (String p : header.split(",")) {
                String[] kv = p.trim().split("=", 2);
                parts.put(kv[0], kv[1]);
            }
            long t = Long.parseLong(parts.get("t"));

            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((parts.get("t") + ".").getBytes(StandardCharsets.UTF_8));
            byte[] expected = mac.doFinal(body);

            boolean match = MessageDigest.isEqual(expected, HexFormat.of().parseHex(parts.get("v1")));
            boolean fresh = Math.abs(System.currentTimeMillis() / 1000 - t) <= 300;
            if (match && fresh) return;
        } catch (Exception ignored) {
            // bad header format
        }
        throw error(HttpStatus.UNAUTHORIZED, "Invalid signature");
    }

    private ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}