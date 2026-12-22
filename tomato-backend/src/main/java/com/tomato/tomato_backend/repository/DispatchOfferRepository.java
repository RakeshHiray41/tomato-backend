package com.tomato.tomato_backend.repository;

import com.tomato.tomato_backend.entity.DispatchOffer;
import java.time.Instant;
import java.util.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface DispatchOfferRepository extends JpaRepository<DispatchOffer, UUID> {
    Optional<DispatchOffer> findFirstByOrderIdAndStatus(UUID orderId, DispatchOffer.Status status);
    List<DispatchOffer> findByOrderIdAndCreatedAtAfter(UUID orderId, Instant after);
    List<DispatchOffer> findByRiderIdAndStatusAndExpiresAtAfter(UUID riderId, DispatchOffer.Status status, Instant now);
    List<DispatchOffer> findByRiderIdInAndStatusAndExpiresAtAfter(Collection<UUID> riderIds,
                                                                  DispatchOffer.Status status, Instant now);
    @Query("select f.orderId from DispatchOffer f where f.id = :id and f.riderId = :riderId")
    Optional<UUID> findOrderId(@Param("id") UUID id, @Param("riderId") UUID riderId);
    long countByRiderIdAndStatusAndExpiresAtAfter(UUID riderId, DispatchOffer.Status status, Instant now);
}