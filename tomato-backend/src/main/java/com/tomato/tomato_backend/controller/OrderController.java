package com.tomato.tomato_backend.controller;

import com.tomato.tomato_backend.dto.*;
import com.tomato.tomato_backend.entity.Role;
import com.tomato.tomato_backend.service.OrderService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    private final OrderService orders;

    public OrderController(OrderService orders) { this.orders = orders; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse create(@RequestAttribute("userId") UUID userId, @RequestAttribute("role") Role role,
                                @RequestHeader("Idempotency-Key") String key,
                                @Valid @RequestBody CreateOrderRequest r) {
        return orders.create(userId, role, key, r);
    }

    @GetMapping("/{id}")
    public OrderResponse get(@PathVariable("id") UUID id, @RequestAttribute("userId") UUID userId,
                             @RequestAttribute("role") Role role) {
        return orders.get(id, userId, role);
    }

    @PostMapping("/{id}/status")
    public OrderResponse status(@PathVariable("id") UUID id, @RequestAttribute("userId") UUID userId,
                                @RequestAttribute("role") Role role, @Valid @RequestBody StatusRequest r) {
        return orders.changeStatus(id, userId, role, r.status());
    }
}