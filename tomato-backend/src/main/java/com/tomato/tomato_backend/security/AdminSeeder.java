package com.tomato.tomato_backend.security;

import com.tomato.tomato_backend.entity.*;
import com.tomato.tomato_backend.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class AdminSeeder implements CommandLineRunner {
    private final UserRepository users;
    private final String email;
    private final String password;

    public AdminSeeder(UserRepository users, @Value("${app.admin-email:}") String email,
                       @Value("${app.admin-password:}") String password) {
        this.users = users;
        this.email = email;
        this.password = password;
    }

    @Override
    public void run(String... args) {
        if (email.isBlank() || password.isBlank() || users.findByEmail(email).isPresent()) return;
        User u = new User();
        u.email = email;
        u.passwordHash = new BCryptPasswordEncoder().encode(password);
        u.role = Role.ADMIN;
        users.save(u);
    }
}