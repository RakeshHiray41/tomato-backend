package com.tomato.tomato_backend.service;

import com.tomato.tomato_backend.dto.OrderResponse;
import com.tomato.tomato_backend.entity.*;
import com.tomato.tomato_backend.repository.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DispatchService {
    private static final List<OrderStatus> ACTIVE = List.of(OrderStatus.READY, OrderStatus.PICKED_UP);

    private final DispatchJobRepository jobs;
    private final DispatchOfferRepository offers;
    private final OrderRepository orders;
    private final UserRepository users;
    private final LocationService locations;
    private final TransactionTemplate tx;
    private final double radiusKm;

    public DispatchService(DispatchJobRepository jobs, DispatchOfferRepository offers, OrderRepository orders,
                           UserRepository users, LocationService locations, PlatformTransactionManager manager,
                           @Value("${app.dispatch-radius-km:5}") double radiusKm) {
        this.jobs = jobs;
        this.offers = offers;
        this.orders = orders;
        this.users = users;
        this.locations = locations;
        this.tx = new TransactionTemplate(manager);
        this.radiusKm = radiusKm;
    }

    @Scheduled(fixedDelay = 500)
    public void work() {
        for (int i = 0; i < 20; i++) {
            if (!Boolean.TRUE.equals(tx.execute(s -> processOne()))) break;
        }
    }

    private boolean processOne() {
        Instant now = Instant.now();
        DispatchJob job = jobs.lockNextDue(now).orElse(null);
        if (job == null) return false;

        Order order = orders.lockById(job.orderId).orElse(null);
        if (order == null || order.status != OrderStatus.READY || order.riderId != null) {
            jobs.delete(job);
            return true;
        }

        var pending = offers.findFirstByOrderIdAndStatus(order.id, DispatchOffer.Status.PENDING).orElse(null);
        if (pending != null) {
            if (pending.expiresAt.isAfter(now)) {
                job.runAt = pending.expiresAt;
                return true;
            }
            pending.status = DispatchOffer.Status.EXPIRED;
        }

        UUID riderId = chooseRider(order, now);
        if (riderId == null) {
            job.runAt = now.plusSeconds(2);
            return true;
        }
        DispatchOffer offer = new DispatchOffer();
        offer.orderId = order.id;
        offer.riderId = riderId;
        offers.save(offer);
        job.runAt = offer.expiresAt;
        return true;
    }

    private UUID chooseRider(Order order, Instant now) {
        User restaurant = users.findById(order.restaurantId).orElse(null);
        if (restaurant == null || restaurant.lat == null || restaurant.lng == null) return null;

        List<UUID> near = new ArrayList<>(locations.nearest(restaurant.lat, restaurant.lng, radiusKm));
        offers.findByOrderIdAndCreatedAtAfter(order.id, now.minusSeconds(120))
                .forEach(f -> near.remove(f.riderId));
        if (near.isEmpty()) return null;

        Map<UUID, Long> load = Stream.concat(
                        orders.findByRiderIdInAndStatusIn(near, ACTIVE).stream().map(o -> o.riderId),
                        offers.findByRiderIdInAndStatusAndExpiresAtAfter(near, DispatchOffer.Status.PENDING, now)
                                .stream().map(f -> f.riderId))
                .collect(Collectors.groupingBy(id -> id, Collectors.counting()));
        Map<UUID, User> riders = users.findAllById(near).stream()
                .collect(Collectors.toMap(u -> u.id, u -> u));

        return near.stream()
                .filter(id -> riders.containsKey(id) && riders.get(id).capacity != null)
                .filter(id -> load.getOrDefault(id, 0L) < riders.get(id).capacity)
                .findFirst().orElse(null);
    }

    public List<Map<String, Object>> offersFor(UUID riderId) {
        return offers.findByRiderIdAndStatusAndExpiresAtAfter(riderId, DispatchOffer.Status.PENDING, Instant.now())
                .stream()
                .map(f -> Map.<String, Object>of("offer_id", f.id, "order_id", f.orderId))
                .toList();
    }

    @Transactional
    public OrderResponse accept(UUID riderId, UUID offerId) {
        UUID orderId = offers.findOrderId(offerId, riderId)
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Offer not found"));
        // lock order first, then rider
        Order order = orders.lockById(orderId).orElseThrow();
        User rider = users.lockById(riderId).orElseThrow();
        DispatchOffer offer = offers.findById(offerId).orElseThrow();

        if (offer.status == DispatchOffer.Status.ACCEPTED && riderId.equals(order.riderId))
            return OrderResponse.of(order);
        if (offer.status != DispatchOffer.Status.PENDING || !offer.expiresAt.isAfter(Instant.now()))
            throw error(HttpStatus.CONFLICT, "Offer expired");
        if (order.status != OrderStatus.READY || order.riderId != null)
            throw error(HttpStatus.CONFLICT, "Order is not available");
        if (orders.countByRiderIdAndStatusIn(riderId, ACTIVE) >= rider.capacity)
            throw error(HttpStatus.CONFLICT, "Rider is at capacity");

        order.riderId = riderId;
        offer.status = DispatchOffer.Status.ACCEPTED;
        return OrderResponse.of(order);
    }

    private ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}