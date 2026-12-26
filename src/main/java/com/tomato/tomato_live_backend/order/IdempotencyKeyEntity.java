package com.tomato.tomato_live_backend.order;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKeyEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "idem_key", nullable = false, length = 255)
    private String idemKey;

    @Column(name = "actor_id", nullable = false)
    private UUID actorId;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "status_code", nullable = false)
    private int statusCode;

    @Column(name = "response_body", nullable = false, columnDefinition = "TEXT")
    private String responseBody;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public IdempotencyKeyEntity() {}

    public IdempotencyKeyEntity(String idemKey, UUID actorId, String requestHash, int statusCode, String responseBody) {
        this.idemKey = idemKey;
        this.actorId = actorId;
        this.requestHash = requestHash;
        this.statusCode = statusCode;
        this.responseBody = responseBody;
        this.createdAt = Instant.now();
    }

    public String getRequestHash() { return requestHash; }
    public int getStatusCode() { return statusCode; }
    public String getResponseBody() { return responseBody; }
}