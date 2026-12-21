package com.tomato.tomato_backend.service;

import com.tomato.tomato_backend.dto.*;
import com.tomato.tomato_backend.entity.*;
import com.tomato.tomato_backend.repository.UserRepository;
import com.tomato.tomato_backend.security.JwtService;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthService {
    private final UserRepository users;
    private final JwtService jwt;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    public AuthService(UserRepository users, JwtService jwt) {
        this.users = users;
        this.jwt = jwt;
    }

    public AuthResponse register(RegisterRequest r) {
        if (r.role() == Role.ADMIN)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cannot register as admin");
        if (users.findByEmail(r.email()).isPresent())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email already registered");
        User u = new User();
        u.email = r.email();
        u.passwordHash = encoder.encode(r.password());
        u.role = r.role();
        if (u.role == Role.RIDER) u.capacity = 2;
        users.save(u);
        return new AuthResponse(u.id, jwt.create(u));
    }

    public AuthResponse login(LoginRequest r) {
        User u = users.findByEmail(r.email())
                .filter(x -> encoder.matches(r.password(), x.passwordHash))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Wrong email or password"));
        return new AuthResponse(u.id, jwt.create(u));
    }
}