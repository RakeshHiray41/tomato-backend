package com.tomato.tomato_backend.repository;

import com.tomato.tomato_backend.entity.PaymentEvent;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentEventRepository extends JpaRepository<PaymentEvent, String> {}