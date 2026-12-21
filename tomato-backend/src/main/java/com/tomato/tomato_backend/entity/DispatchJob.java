package com.tomato.tomato_backend.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dispatch_job")
public class DispatchJob {
    @Id public UUID orderId;
    public Instant runAt = Instant.now();
}