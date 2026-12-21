package com.tomato.tomato_backend.controller;

import com.tomato.tomato_backend.dto.LocationRequest;
import com.tomato.tomato_backend.entity.Role;
import com.tomato.tomato_backend.service.LocationService;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/riders/{id}/location")
public class RiderController {
    private final LocationService locations;

    public RiderController(LocationService locations) { this.locations = locations; }

    @PostMapping
    public Map<String, Object> ping(@PathVariable("id") UUID id, @RequestAttribute("userId") UUID userId,
                                    @RequestAttribute("role") Role role,
                                    @Valid @RequestBody LocationRequest r) {
        checkSelf(id, userId, role);
        locations.save(id, r.lat(), r.lng());
        return Map.of("status", "ok");
    }

    @GetMapping
    public Map<String, Object> get(@PathVariable("id") UUID id, @RequestAttribute("userId") UUID userId,
                                   @RequestAttribute("role") Role role) {
        checkSelf(id, userId, role);
        Map<String, Object> result = new HashMap<>();
        result.put("online", locations.isOnline(id));
        locations.position(id).ifPresent(p -> {
            result.put("lat", p.getY());
            result.put("lng", p.getX());
        });
        return result;
    }

    private void checkSelf(UUID id, UUID userId, Role role) {
        if (role != Role.RIDER || !id.equals(userId))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the rider can access this");
    }
}