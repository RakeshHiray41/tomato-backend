package com.tomato.tomato_backend.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "orders", uniqueConstraints = @UniqueConstraint(columnNames = {"customerId", "idempotencyKey"}))
public class Order {
    @Id public UUID id = UUID.randomUUID();
    public UUID customerId;
    public UUID restaurantId;
    public UUID riderId;
    public String idempotencyKey;
    @Column(columnDefinition = "text") public String requestBody;
    public long total;
    public boolean paid;
    @Enumerated(EnumType.STRING) public OrderStatus status = OrderStatus.PLACED;
    public Instant createdAt = Instant.now();
    public Instant updatedAt = Instant.now(); // last status change
    public Double pickupLat;
    public Double pickupLng;
    public Double dropLat;
    public Double dropLng;
    @Transient private OrderStatus loadedStatus;

    @PostLoad
    void remember() { loadedStatus = status; }

    @PreUpdate
    void trackStatusChange() {
        if (status != loadedStatus) {
            updatedAt = Instant.now();
            loadedStatus = status;
        }
    }
}