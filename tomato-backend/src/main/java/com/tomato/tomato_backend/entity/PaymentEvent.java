package com.tomato.tomato_backend.entity;

import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "payment_event")
public class PaymentEvent {
    @Id public String id;
    public UUID orderId;
}