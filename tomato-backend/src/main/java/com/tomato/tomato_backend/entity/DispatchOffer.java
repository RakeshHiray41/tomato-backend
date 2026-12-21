package com.tomato.tomato_backend.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dispatch_offer", indexes = {@Index(columnList = "orderId"), @Index(columnList = "riderId")})
public class DispatchOffer {
    public enum Status { PENDING, ACCEPTED, EXPIRED }

    @Id public UUID id = UUID.randomUUID();
    public UUID orderId;
    public UUID riderId;
    @Enumerated(EnumType.STRING) public Status status = Status.PENDING;
    public Instant createdAt = Instant.now();
    public Instant expiresAt = Instant.now().plusSeconds(30);
}