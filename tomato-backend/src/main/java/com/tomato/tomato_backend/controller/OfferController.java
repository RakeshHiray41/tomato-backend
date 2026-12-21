package com.tomato.tomato_backend.controller;

import com.tomato.tomato_backend.dto.OrderResponse;
import com.tomato.tomato_backend.entity.Role;
import com.tomato.tomato_backend.service.DispatchService;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/riders/{id}/offers")
public class OfferController {
    private final DispatchService dispatch;

    public OfferController(DispatchService dispatch) { this.dispatch = dispatch; }

    @GetMapping
    public Map<String, Object> list(@PathVariable("id") UUID id, @RequestAttribute("userId") UUID userId,
                                    @RequestAttribute("role") Role role) {
        checkSelf(id, userId, role);
        return Map.of("offers", dispatch.offersFor(id));
    }

    @PostMapping("/{offerId}/accept")
    public OrderResponse accept(@PathVariable("id") UUID id, @PathVariable("offerId") UUID offerId,
                                @RequestAttribute("userId") UUID userId, @RequestAttribute("role") Role role) {
        checkSelf(id, userId, role);
        return dispatch.accept(id, offerId);
    }

    private void checkSelf(UUID id, UUID userId, Role role) {
        if (role != Role.RIDER || !id.equals(userId))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the rider can access this");
    }
}