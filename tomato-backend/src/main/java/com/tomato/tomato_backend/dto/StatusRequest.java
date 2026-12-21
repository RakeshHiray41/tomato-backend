package com.tomato.tomato_backend.dto;

import com.tomato.tomato_backend.entity.OrderStatus;
import jakarta.validation.constraints.NotNull;

public record StatusRequest(@NotNull OrderStatus status) {}