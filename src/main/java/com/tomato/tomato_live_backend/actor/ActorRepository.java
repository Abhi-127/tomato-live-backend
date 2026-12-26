package com.tomato.tomato_live_backend.actor;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface ActorRepository extends JpaRepository<ActorEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM ActorEntity a WHERE a.id = :id")
    Optional<ActorEntity> findByIdForUpdate(@Param("id") UUID id);
}