package com.tomato.tomato_backend.dto;

import jakarta.validation.constraints.*;

public record LocationRequest(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                              @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {}