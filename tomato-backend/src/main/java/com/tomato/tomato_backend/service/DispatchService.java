package com.tomato.tomato_backend.service;

import com.tomato.tomato_backend.dto.OrderResponse;
import com.tomato.tomato_backend.entity.*;
import com.tomato.tomato_backend.repository.*;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private static final List<OrderStatus> ACTIVE = List.of(OrderStatus.READY, OrderStatus.PICKED_UP);
    private static final long GIVE_UP_AFTER_SECONDS = 1200; // stop searching for an order after 20 minutes

    private record Cached(long at, List<UUID> riders) {}

    private final DispatchJobRepository jobs;
    private final DispatchOfferRepository offers;
    private final OrderRepository orders;
    private final UserRepository users;
    private final LocationService locations;
    private final TransactionTemplate tx;
    private final double radiusKm;
    private final int workers;
    private final ExecutorService pool;
    private final Map<String, Cached> nearCache = new ConcurrentHashMap<>();

    public DispatchService(DispatchJobRepository jobs, DispatchOfferRepository offers, OrderRepository orders,
                           UserRepository users, LocationService locations, PlatformTransactionManager manager,
                           @Value("${app.dispatch-radius-km:5}") double radiusKm,
                           @Value("${app.dispatch-workers:3}") int workers) {
        this.jobs = jobs;
        this.offers = offers;
        this.orders = orders;
        this.users = users;
        this.locations = locations;
        this.tx = new TransactionTemplate(manager);
        this.radiusKm = radiusKm;
        this.workers = workers;
        this.pool = Executors.newFixedThreadPool(workers);
    }

    @PreDestroy
    void stop() { pool.shutdownNow(); }

    @Scheduled(fixedDelay = 500)
    public void work() {
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < workers; i++) tasks.add(() -> { drain(); return null; });
        try {
            pool.invokeAll(tasks);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void drain() {
        for (int i = 0; i < 10; i++) {
            try {
                if (!Boolean.TRUE.equals(tx.execute(s -> processOne()))) return;
            } catch (Exception e) {
                log.warn("Dispatch job failed: {}", e.getMessage());
                return;
            }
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
            Instant readySince = order.updatedAt != null ? order.updatedAt : order.createdAt;
            long waited = Duration.between(readySince, now).toSeconds();
            if (waited > GIVE_UP_AFTER_SECONDS) {
                log.warn("No rider found for order {} after {} s, giving up", order.id, waited);
                jobs.delete(job);
                return true;
            }
            job.runAt = now.plusSeconds(waited < 60 ? 3 : waited < 300 ? 10 : 30);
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
        Double lat = order.pickupLat, lng = order.pickupLng;
        if (lat == null || lng == null) {
            User restaurant = users.findById(order.restaurantId).orElse(null);
            if (restaurant == null || restaurant.lat == null || restaurant.lng == null) return null;
            lat = restaurant.lat;
            lng = restaurant.lng;
        }

        List<UUID> near = new ArrayList<>(nearbyRiders(lat, lng));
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

        int tries = 0;
        for (UUID id : near) {
            User rider = riders.get(id);
            if (rider == null || rider.capacity == null || load.getOrDefault(id, 0L) >= rider.capacity) continue;
            if (++tries > 5) break;
            // lock this rider, then count again: another worker may have just offered to the same rider
            if (users.lockById(id).isEmpty()) continue;
            long current = orders.countByRiderIdAndStatusIn(id, ACTIVE)
                    + offers.countByRiderIdAndStatusAndExpiresAtAfter(id, DispatchOffer.Status.PENDING, now);
            if (current < rider.capacity) return id;
        }
        return null;
    }

    /** Redis search for riders near a restaurant, reused for 2 seconds by all jobs at the same place. */
    private List<UUID> nearbyRiders(double lat, double lng) {
        String key = Math.round(lat * 1000) + ":" + Math.round(lng * 1000);
        long nowMs = System.currentTimeMillis();
        Cached cached = nearCache.get(key);
        if (cached != null && nowMs - cached.at() < 2000) return cached.riders();
        List<UUID> list = locations.nearest(lat, lng, radiusKm);
        if (nearCache.size() > 1000) nearCache.clear();
        nearCache.put(key, new Cached(nowMs, list));
        return list;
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