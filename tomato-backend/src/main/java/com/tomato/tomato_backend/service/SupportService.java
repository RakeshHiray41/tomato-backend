package com.tomato.tomato_backend.service;

import com.tomato.tomato_backend.dto.AskRequest;
import com.tomato.tomato_backend.entity.*;
import com.tomato.tomato_backend.repository.OrderRepository;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SupportService {
    private static final Logger log = LoggerFactory.getLogger(SupportService.class);
    private static final String PROMPT = """
            You are a food delivery support agent. Always call a tool to get order data before answering.
            State only facts returned by tools. Never guess a status, time or reason.
            Write order statuses exactly as returned, in capitals. Reply briefly in the user's language.""";

    private final OrderRepository orders;
    private final LocationService locations;
    private final String apiKey;
    private final String model;
    private final RestClient http;

    public SupportService(OrderRepository orders, LocationService locations,
                          @Value("${app.gemini-api-key:}") String apiKey,
                          @Value("${app.gemini-model:gemini-3.8-flash}") String model) {
        this.orders = orders;
        this.locations = locations;
        this.apiKey = apiKey.trim();
        this.model = model.trim();
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(20));
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    public Map<String, Object> ask(UUID userId, Role role, AskRequest r) {
        if (role != Role.CUSTOMER && role != Role.ADMIN)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only customers can use support");

        List<Order> mine = r.orderId() == null
                ? orders.findTop5ByCustomerIdOrderByCreatedAtDesc(userId)
                : List.of(find(r.orderId(), userId, role));
        List<Map<String, Object>> facts = mine.stream().map(this::facts).toList();

        String answer = null;
        if (!apiKey.isBlank() && !facts.isEmpty()) {
            try {
                answer = askGemini(r, facts);
            } catch (Exception e) {
                log.warn("Gemini call failed (model {}): {}", model, e.getMessage(), e);
            }
        }
        boolean fromAi = answer != null && !mentionsWrongStatus(answer, facts);
        return Map.of("answer", fromAi ? answer : fallback(facts),
                "source", fromAi ? "ai" : "fallback",
                "orders", facts);
    }

    /** Ops view: active orders that are late, with the reason. */
    public List<Map<String, Object>> delays() {
        var active = List.of(OrderStatus.PLACED, OrderStatus.ACCEPTED, OrderStatus.READY, OrderStatus.PICKED_UP);
        return orders.findTop100ByStatusInOrderByCreatedAtDesc(active).stream()
                .map(this::facts)
                .filter(f -> (Boolean) f.get("delayed"))
                .toList();
    }

    private Order find(UUID orderId, UUID userId, Role role) {
        Order o = orders.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        if (role != Role.ADMIN && !userId.equals(o.customerId))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not your order");
        return o;
    }

    private Map<String, Object> facts(Order o) {
        Instant since = o.updatedAt != null ? o.updatedAt : o.createdAt;
        long inStatus = Duration.between(since, Instant.now()).toMinutes();
        boolean riderOnline = o.riderId != null && locations.isOnline(o.riderId);

        long limit = switch (o.status) {
            case PLACED, READY -> 5;
            case ACCEPTED -> 20;
            case PICKED_UP -> 30;
            default -> Long.MAX_VALUE;
        };
        String reason = switch (o.status) {
            case PLACED -> o.paid ? "RESTAURANT_NOT_ACCEPTED" : "PAYMENT_PENDING";
            case ACCEPTED -> "KITCHEN_PREPARING";
            case READY -> o.riderId == null ? "NO_RIDER_ASSIGNED"
                    : riderOnline ? "WAITING_FOR_PICKUP" : "RIDER_OFFLINE";
            case PICKED_UP -> riderOnline ? "IN_TRANSIT" : "RIDER_OFFLINE";
            case DELIVERED -> "DELIVERED";
            case CANCELLED -> "CANCELLED";
        };

        Map<String, Object> f = new LinkedHashMap<>();
        f.put("order_id", o.id.toString());
        f.put("status", o.status.name());
        f.put("paid", o.paid);
        f.put("rider_assigned", o.riderId != null);
        f.put("rider_online", riderOnline);
        f.put("minutes_since_order", Duration.between(o.createdAt, Instant.now()).toMinutes());
        f.put("minutes_in_status", inStatus);
        f.put("delayed", inStatus > limit);
        f.put("delay_reason", reason);
        return f;
    }

    @SuppressWarnings("unchecked")
    private String askGemini(AskRequest r, List<Map<String, Object>> facts) {
        String question = r.question() + (r.orderId() == null ? "" : "\norder_id: " + r.orderId());
        List<Object> contents = new ArrayList<>();
        contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", question))));
        boolean usedTool = false;

        var tools = List.of(Map.of("functionDeclarations", List.of(
                Map.of("name", "get_my_orders",
                        "description", "The customer's recent orders with status and delay reason"),
                Map.of("name", "get_order_status",
                        "description", "Status and delay reason of one order",
                        "parameters", Map.of("type", "OBJECT",
                                "properties", Map.of("order_id", Map.of("type", "STRING")),
                                "required", List.of("order_id"))))));

        for (int round = 0; round < 3; round++) {
            Map<String, Object> response = http.post()
                    .uri("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent")
                    .header("x-goog-api-key", apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("systemInstruction", Map.of("parts", List.of(Map.of("text", PROMPT))),
                            "contents", contents, "tools", tools))
                    .retrieve()
                    .body(Map.class);

            var candidate = (Map<String, Object>) ((List<Object>) response.get("candidates")).get(0);
            var content = (Map<String, Object>) candidate.get("content");
            var parts = (List<Map<String, Object>>) content.get("parts");

            List<Object> results = new ArrayList<>();
            StringBuilder text = new StringBuilder();
            for (var part : parts) {
                var call = (Map<String, Object>) part.get("functionCall");
                if (call != null) results.add(Map.of("functionResponse", runTool(call, facts)));
                else if (part.get("text") != null && !Boolean.TRUE.equals(part.get("thought")))
                    text.append(part.get("text"));
            }
            if (results.isEmpty()) return usedTool && !text.isEmpty() ? text.toString() : null;

            usedTool = true;
            contents.add(content); // sent back unchanged, Gemini requires this
            contents.add(Map.of("role", "user", "parts", results));
        }
        return null;
    }

    private Map<String, Object> runTool(Map<String, Object> call, List<Map<String, Object>> facts) {
        Object result = facts;
        if ("get_order_status".equals(call.get("name"))) {
            Object id = call.get("args") instanceof Map<?, ?> args ? args.get("order_id") : null;
            result = facts.stream().filter(f -> f.get("order_id").equals(id)).toList();
        }
        Map<String, Object> response = new HashMap<>();
        response.put("name", call.get("name"));
        response.put("response", Map.of("orders", result));
        if (call.get("id") != null) response.put("id", call.get("id"));
        return response;
    }

    private boolean mentionsWrongStatus(String answer, List<Map<String, Object>> facts) {
        for (OrderStatus s : OrderStatus.values()) {
            boolean said = Pattern.compile("\\b" + s.name() + "\\b").matcher(answer).find();
            if (said && facts.stream().noneMatch(f -> f.get("status").equals(s.name()))) return true;
        }
        return false;
    }

    private String fallback(List<Map<String, Object>> facts) {
        if (facts.isEmpty()) return "You have no orders yet.";
        var f = facts.get(0);
        return "Your latest order " + f.get("order_id") + " is " + f.get("status")
                + ". Current stage: " + f.get("delay_reason").toString().replace('_', ' ').toLowerCase()
                + ((Boolean) f.get("delayed") ? ". It is taking longer than expected." : ".");
    }
}