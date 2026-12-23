package com.tomato.tomato_backend.service;

import com.tomato.tomato_backend.entity.*;
import com.tomato.tomato_backend.repository.OrderRepository;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.data.geo.Point;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class TrackingService {
    private final OrderRepository orders;
    private final LocationService locations;
    private final Map<UUID, Set<SseEmitter>> subscribers = new ConcurrentHashMap<>();

    public TrackingService(OrderRepository orders, LocationService locations) {
        this.orders = orders;
        this.locations = locations;
    }

    public SseEmitter subscribe(UUID orderId) {
        Order order = orders.findById(orderId).orElseThrow();
        SseEmitter emitter = new SseEmitter(30 * 60 * 1000L);
        emitter.onCompletion(() -> remove(orderId, emitter));
        emitter.onTimeout(emitter::complete);
        emitter.onError(e -> remove(orderId, emitter));
        if (send(emitter, snapshot(order)) && !finished(order))
            subscribers.computeIfAbsent(orderId, k -> ConcurrentHashMap.newKeySet()).add(emitter);
        else
            emitter.complete();
        return emitter;
    }

    @Scheduled(fixedDelay = 2000)
    public void push() {
        if (subscribers.isEmpty()) return;
        for (Order order : orders.findAllById(subscribers.keySet())) {
            var data = snapshot(order);
            for (SseEmitter emitter : subscribers.getOrDefault(order.id, Set.of())) {
                if (!send(emitter, data)) remove(order.id, emitter);
                else if (finished(order)) emitter.complete();
            }
        }
    }

    public void notifyChanged(UUID orderId) {
        if (!subscribers.containsKey(orderId)) return;
        orders.findById(orderId).ifPresent(order -> {
            var data = snapshot(order);
            for (SseEmitter emitter : subscribers.getOrDefault(orderId, Set.of())) {
                if (!send(emitter, data)) remove(orderId, emitter);
                else if (finished(order)) emitter.complete();
            }
        });
    }

    private boolean send(SseEmitter emitter, Object data) {
        try {
            emitter.send(SseEmitter.event().name("update").data(data, MediaType.APPLICATION_JSON));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void remove(UUID orderId, SseEmitter emitter) {
        subscribers.computeIfPresent(orderId, (k, set) -> {
            set.remove(emitter);
            return set.isEmpty() ? null : set;
        });
    }

    private boolean finished(Order o) {
        return o.status == OrderStatus.DELIVERED || o.status == OrderStatus.CANCELLED;
    }

    private Map<String, Object> snapshot(Order o) {
        Point rider = null;
        boolean online = false;
        if (o.riderId != null && !finished(o)) {
            rider = locations.position(o.riderId).orElse(null);
            online = locations.isOnline(o.riderId);
        }
        Map<String, Object> data = new HashMap<>();
        data.put("orderId", o.id);
        data.put("status", o.status);
        data.put("riderId", o.riderId);
        data.put("riderOnline", online);
        data.put("riderLocation", rider == null ? null : Map.of("lat", rider.getY(), "lng", rider.getX()));
        data.put("etaSeconds", eta(o, rider));
        return data;
    }

    private long eta(Order o, Point rider) {
        if (finished(o)) return 0;
        long delivery = travel(o.pickupLat, o.pickupLng, o.dropLat, o.dropLng, 600);
        if (o.status == OrderStatus.PICKED_UP)
            return rider == null ? delivery : travel(rider.getY(), rider.getX(), o.dropLat, o.dropLng, 600);
        long prep = o.status == OrderStatus.READY ? 0 : 900;
        long toPickup = rider == null ? 300
                : travel(rider.getY(), rider.getX(), o.pickupLat, o.pickupLng, 300);
        return Math.max(prep, toPickup) + delivery;
    }

    private long travel(Double lat1, Double lng1, Double lat2, Double lng2, long fallback) {
        if (lat1 == null || lng1 == null || lat2 == null || lng2 == null) return fallback;
        double dLat = Math.toRadians(lat2 - lat1), dLng = Math.toRadians(lng2 - lng1);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLng / 2), 2);
        double km = 6371 * 2 * Math.asin(Math.sqrt(a));
        return Math.round(km / 20 * 3600);
    }
}