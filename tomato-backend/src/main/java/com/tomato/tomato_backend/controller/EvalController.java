package com.tomato.tomato_backend.controller;

import com.tomato.tomato_backend.dto.ActorsRequest;
import com.tomato.tomato_backend.service.EvalService;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "app.eval-enabled", havingValue = "true")
public class EvalController {
    private final EvalService eval;

    public EvalController(EvalService eval) { this.eval = eval; }

    @PostMapping("/api/eval/actors")
    public Map<String, Object> actors(@Valid @RequestBody ActorsRequest r) {
        return eval.createActors(r);
    }
}