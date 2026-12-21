package com.tomato.tomato_backend.service;

import com.tomato.tomato_backend.dto.ActorsRequest;
import com.tomato.tomato_backend.entity.Role;
import com.tomato.tomato_backend.entity.User;
import com.tomato.tomato_backend.repository.UserRepository;
import com.tomato.tomato_backend.security.JwtService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class EvalService {
    private final UserRepository users;
    private final JwtService jwt;

    public EvalService(UserRepository users, JwtService jwt) {
        this.users = users;
        this.jwt = jwt;
    }

    public Map<String, Object> createActors(ActorsRequest a) {
        int capacity = a.riderCapacity() == null ? 2 : a.riderCapacity();
        ActorsRequest.Near near = a.near();
        ActorsRequest.Near customerNear = near == null || near.lat() == null || near.lng() == null
                ? null : new ActorsRequest.Near(near.lat() + 0.01, near.lng() + 0.01);
        return Map.of(
                "riders", make(a.riders(), Role.RIDER, capacity, null),
                "restaurants", make(a.restaurants(), Role.RESTAURANT, null, near),
                "customers", make(a.customers(), Role.CUSTOMER, null, customerNear));
    }

    private List<Map<String, Object>> make(int n, Role role, Integer capacity, ActorsRequest.Near near) {
        List<User> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            User u = new User();
            u.role = role;
            u.capacity = capacity;
            if (near != null) {
                u.lat = near.lat();
                u.lng = near.lng();
            }
            list.add(u);
        }
        users.saveAll(list);
        return list.stream().map(u -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", u.id);
            m.put("token", jwt.create(u));
            if (capacity != null) m.put("capacity", capacity);
            return m;
        }).toList();
    }
}