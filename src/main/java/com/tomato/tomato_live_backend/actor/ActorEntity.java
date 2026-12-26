package com.tomato.tomato_live_backend.actor;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "actors")
public class ActorEntity {

    @Id
    private UUID id;

    @Column(nullable = false, length = 120)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ActorRole role;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "active_orders", nullable = false)
    private int activeOrders;

    private Double lat;
    private Double lng;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public ActorEntity() {}

    public ActorEntity(UUID id, String name, ActorRole role, int capacity, Double lat, Double lng) {
        this.id = id;
        this.name = name;
        this.role = role;
        this.capacity = capacity;
        this.activeOrders = 0;
        this.lat = lat;
        this.lng = lng;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public ActorRole getRole() { return role; }
    public int getCapacity() { return capacity; }
    public int getActiveOrders() { return activeOrders; }
    public void setActiveOrders(int activeOrders) { this.activeOrders = activeOrders; }
    public Double getLat() { return lat; }
    public void setLat(Double lat) { this.lat = lat; }
    public Double getLng() { return lng; }
    public void setLng(Double lng) { this.lng = lng; }
    public Instant getCreatedAt() { return createdAt; }
}