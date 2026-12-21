package com.tomato.tomato_backend.repository;

import com.tomato.tomato_backend.entity.Order;
import com.tomato.tomato_backend.entity.OrderStatus;
import jakarta.persistence.LockModeType;
import java.util.*;
import org.springframework.data.jpa.repository.*;

public interface OrderRepository extends JpaRepository<Order, UUID> {
    Optional<Order> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> lockById(UUID id);

    long countByRiderIdAndStatusIn(UUID riderId, Collection<OrderStatus> statuses);
    List<Order> findByRiderIdInAndStatusIn(Collection<UUID> riderIds, Collection<OrderStatus> statuses);
}