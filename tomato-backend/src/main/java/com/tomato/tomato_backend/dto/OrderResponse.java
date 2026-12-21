package com.tomato.tomato_backend.dto;

import com.tomato.tomato_backend.entity.*;
import java.util.UUID;

public record OrderResponse(UUID id, OrderStatus status, long total, UUID riderId) {
    public static OrderResponse of(Order o) {
        return new OrderResponse(o.id, o.status, o.total, o.riderId);
    }
}