package com.tomato.tomato_backend.controller;

import com.tomato.tomato_backend.dto.AskRequest;
import com.tomato.tomato_backend.entity.Role;
import com.tomato.tomato_backend.service.SupportService;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/support")
public class SupportController {
    private final SupportService support;

    public SupportController(SupportService support) { this.support = support; }

    @PostMapping("/ask")
    public Map<String, Object> ask(@RequestAttribute("userId") UUID userId, @RequestAttribute("role") Role role,
                                   @Valid @RequestBody AskRequest r) {
        return support.ask(userId, role, r);
    }

    @GetMapping("/delays")
    public List<Map<String, Object>> delays(@RequestAttribute("role") Role role) {
        if (role != Role.ADMIN) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin only");
        return support.delays();
    }
}