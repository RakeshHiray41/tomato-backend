package com.tomato.tomato_backend.service;

import com.tomato.tomato_backend.dto.*;
import com.tomato.tomato_backend.entity.*;
import com.tomato.tomato_backend.repository.*;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class OrderService {
    private final OrderRepository orders;
    private final UserRepository users;
    private final DispatchJobRepository jobs;
    private final TrackingService tracking;

    public OrderService(OrderRepository orders, UserRepository users, DispatchJobRepository jobs, TrackingService tracking) {
        this.orders = orders;
        this.users = users;
        this.jobs = jobs;
        this.tracking = tracking;
    }

    public OrderResponse create(UUID customerId, Role role, String key, CreateOrderRequest r) {
        if (role != Role.CUSTOMER) throw error(HttpStatus.FORBIDDEN, "Only customers can order");
        if (key.isBlank() || key.length() > 200) throw error(HttpStatus.BAD_REQUEST, "Invalid Idempotency-Key");

        var existing = orders.findByCustomerIdAndIdempotencyKey(customerId, key);
        if (existing.isPresent()) return replay(existing.get(), r);

        User restaurant = users.findById(r.restaurantId()).filter(u -> u.role == Role.RESTAURANT)
                .orElseThrow(() -> error(HttpStatus.BAD_REQUEST, "Restaurant not found"));
        User customer = users.findById(customerId).orElse(null);

        Order o = new Order();
        o.customerId = customerId;
        o.restaurantId = r.restaurantId();
        o.idempotencyKey = key;
        o.requestBody = r.toString();
        o.total = r.items().stream().mapToLong(i -> i.price() * i.quantity()).sum();
        o.pickupLat = restaurant.lat;
        o.pickupLng = restaurant.lng;
        o.dropLat = r.dropLat() != null ? r.dropLat() : customer == null ? null : customer.lat;
        o.dropLng = r.dropLng() != null ? r.dropLng() : customer == null ? null : customer.lng;
        try {
            return OrderResponse.of(orders.saveAndFlush(o));
        } catch (DataIntegrityViolationException e) {
            // another request with the same key saved first
            return replay(orders.findByCustomerIdAndIdempotencyKey(customerId, key).orElseThrow(() -> e), r);
        }
    }

    public OrderResponse get(UUID id, UUID userId, Role role) {
        Order o = orders.findById(id).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Order not found"));
        checkAccess(o, userId, role);
        return OrderResponse.of(o);
    }

    @Transactional
    public OrderResponse changeStatus(UUID id, UUID userId, Role role, OrderStatus next) {
        Order o = orders.lockById(id).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Order not found"));
        checkAccess(o, userId, role);
        if (!o.status.canMoveTo(next))
            throw error(HttpStatus.CONFLICT, "Cannot move from " + o.status + " to " + next);

        boolean allowed = switch (next) {
            case ACCEPTED, READY -> role == Role.RESTAURANT;
            case PICKED_UP, DELIVERED -> role == Role.RIDER;
            case CANCELLED -> role == Role.ADMIN
                    || (role == Role.CUSTOMER && o.status == OrderStatus.PLACED)
                    || (role == Role.RESTAURANT && o.status != OrderStatus.READY);
            default -> false;
        };
        if (!allowed) throw error(HttpStatus.FORBIDDEN, "Your role cannot do this now");
        if (next == OrderStatus.ACCEPTED && !o.paid)
            throw error(HttpStatus.CONFLICT, "Payment not received");

        o.status = next;
        UUID orderId = o.id;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() { tracking.notifyChanged(orderId); }
        });
        if (next == OrderStatus.READY) {
            DispatchJob job = new DispatchJob();
            job.orderId = o.id;
            jobs.save(job);
        }
        return OrderResponse.of(o);
    }

    private OrderResponse replay(Order o, CreateOrderRequest r) {
        if (!o.requestBody.equals(r.toString()))
            throw error(HttpStatus.CONFLICT, "Idempotency-Key used with a different request");
        return OrderResponse.of(o);
    }

    private void checkAccess(Order o, UUID userId, Role role) {
        boolean ok = role == Role.ADMIN || userId.equals(o.customerId)
                || userId.equals(o.restaurantId) || userId.equals(o.riderId);
        if (!ok) throw error(HttpStatus.FORBIDDEN, "Not your order");
    }

    private ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}