package com.tomato.tomato_backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.*;
import java.util.UUID;

public record AskRequest(@NotBlank @Size(max = 500) String question,
                         @JsonAlias("order_id") UUID orderId) {}