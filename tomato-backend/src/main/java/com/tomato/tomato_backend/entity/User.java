package com.tomato.tomato_backend.entity;

import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "app_user")
public class User {
    @Id public UUID id = UUID.randomUUID();
    @Column(unique = true) public String email;
    public String passwordHash;
    @Enumerated(EnumType.STRING) @Column(nullable = false) public Role role;
    public Integer capacity;
    public Double lat;
    public Double lng;
}