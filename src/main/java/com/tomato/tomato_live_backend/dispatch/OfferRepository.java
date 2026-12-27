package com.tomato.tomato_live_backend.dispatch;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OfferRepository extends JpaRepository<OfferEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OfferEntity o WHERE o.id = :id")
    Optional<OfferEntity> findByIdForUpdate(@Param("id") UUID id);

    List<OfferEntity> findByOrderId(UUID orderId);

    List<OfferEntity> findByRiderIdAndStatusAndExpiresAtAfter(UUID riderId, OfferStatus status, Instant now);

    List<OfferEntity> findByStatusAndExpiresAtBefore(OfferStatus status, Instant now);
}