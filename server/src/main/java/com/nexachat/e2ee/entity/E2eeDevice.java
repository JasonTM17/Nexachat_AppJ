package com.nexachat.e2ee.entity;

import com.nexachat.user.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
/**
 * One device identity key (X25519, 32 bytes) belonging to a signed-in user.
 * The id is client-minted per installation; revocation is a soft flag so a
 * stale {@code deviceId} in an envelope can be diagnosed instead of
 * resurrected.
 */
@Entity
@Table(name = "e2ee_devices")
public class E2eeDevice {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "public_key", nullable = false)
    private byte[] publicKey;

    /** Ed25519 public key for E2EE v2 sender signatures; null for v1-only devices. */
    @Column(name = "signing_public_key")
    private byte[] signingPublicKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    /** Administrator who revoked the key, when revoked through the admin surface. */
    @Column(name = "revoked_by")
    private UUID revokedBy;

    /** Audited admin reason for the revocation; null for user-initiated revocations. */
    @Column(name = "revoke_reason", length = 500)
    private String revokeReason;

    protected E2eeDevice() {
        // JPA only
    }

    public static E2eeDevice register(UUID id, User user, byte[] publicKey) {
        return register(id, user, publicKey, null);
    }

    public static E2eeDevice register(UUID id, User user, byte[] publicKey,
                                      byte[] signingPublicKey) {
        E2eeDevice device = new E2eeDevice();
        device.id = id;
        device.user = user;
        device.publicKey = publicKey;
        device.signingPublicKey = signingPublicKey;
        return device;
    }

    @PrePersist
    public void onPrePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public byte[] getPublicKey() {
        return publicKey;
    }

    public byte[] getSigningPublicKey() {
        return signingPublicKey;
    }

    /** Adds the v2 signing key to an existing active device; null means v1-only. */
    public void setSigningPublicKey(byte[] signingPublicKey) {
        this.signingPublicKey = signingPublicKey;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public UUID getRevokedBy() {
        return revokedBy;
    }

    public String getRevokeReason() {
        return revokeReason;
    }

    public void revoke(Instant at) {
        revoke(at, null, null);
    }

    /** Revokes the key and records admin provenance when supplied. */
    public void revoke(Instant at, UUID revokedBy, String revokeReason) {
        this.revokedAt = at;
        this.revokedBy = revokedBy;
        this.revokeReason = revokeReason;
    }
}
