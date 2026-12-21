package com.tomato.tomato_backend.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.*;

public record ActorsRequest(@Min(0) @Max(500) int riders,
                            @Min(0) @Max(500) int restaurants,
                            @Min(0) @Max(500) int customers,
                            Near near,
                            @JsonProperty("rider_capacity") @Min(1) @Max(10) Integer riderCapacity) {
    public record Near(Double lat, Double lng) {}
}