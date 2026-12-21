package com.tomato.tomato_backend.dto;

import java.util.UUID;

public record AuthResponse(UUID id, String token) {}