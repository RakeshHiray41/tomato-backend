package com.tomato.tomato_backend.dto;

import com.tomato.tomato_backend.entity.Role;
import jakarta.validation.constraints.*;

public record RegisterRequest(@NotBlank @Email String email,
                              @NotBlank @Size(min = 8, max = 72) String password,
                              @NotNull Role role) {}