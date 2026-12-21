package com.tomato.tomato_backend.service;

import java.util.*;
import org.springframework.data.geo.*;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;

@Service
public class LocationService {
    private static final String GEO = "riders:geo";
    private static final String SEEN = "riders:seen";
    private static final long OFFLINE_MS = 60_000;

    private final StringRedisTemplate redis;

    public LocationService(StringRedisTemplate redis) { this.redis = redis; }

    public void save(UUID riderId, double lat, double lng) {
        redis.opsForGeo().add(GEO, new Point(lng, lat), riderId.toString());
        redis.opsForZSet().add(SEEN, riderId.toString(), System.currentTimeMillis());
    }

    public boolean isOnline(UUID riderId) {
        Double seen = redis.opsForZSet().score(SEEN, riderId.toString());
        return seen != null && seen >= System.currentTimeMillis() - OFFLINE_MS;
    }

    public Optional<Point> position(UUID riderId) {
        var list = redis.opsForGeo().position(GEO, riderId.toString());
        return list == null ? Optional.empty() : list.stream().filter(Objects::nonNull).findFirst();
    }

    /** Online riders within radius, nearest first. */
    public List<UUID> nearest(double lat, double lng, double radiusKm) {
        removeOffline();
        var results = redis.opsForGeo().search(GEO, GeoReference.fromCoordinate(lng, lat),
                new Distance(radiusKm, Metrics.KILOMETERS),
                GeoSearchCommandArgs.newGeoSearchArgs().sortAscending().limit(500));
        if (results == null) return List.of();
        return results.getContent().stream()
                .map(r -> UUID.fromString(r.getContent().getName()))
                .toList();
    }

    private void removeOffline() {
        var old = redis.opsForZSet().rangeByScore(SEEN, 0, System.currentTimeMillis() - OFFLINE_MS);
        if (old == null || old.isEmpty()) return;
        Object[] ids = old.toArray();
        redis.opsForZSet().remove(SEEN, ids);
        redis.opsForZSet().remove(GEO, ids);
    }
}