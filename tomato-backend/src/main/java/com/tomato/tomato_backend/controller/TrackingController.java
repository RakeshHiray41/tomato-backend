package com.tomato.tomato_backend.controller;

import com.tomato.tomato_backend.entity.Role;
import com.tomato.tomato_backend.service.*;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class TrackingController {
    private final OrderService orders;
    private final TrackingService tracking;

    public TrackingController(OrderService orders, TrackingService tracking) {
        this.orders = orders;
        this.tracking = tracking;
    }

    @GetMapping("/api/orders/{id}/track")
    public SseEmitter track(@PathVariable("id") UUID id, @RequestAttribute("userId") UUID userId,
                            @RequestAttribute("role") Role role) {
        orders.get(id, userId, role); // 404 / 403 check
        return tracking.subscribe(id);
    }
}