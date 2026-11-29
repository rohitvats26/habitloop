package com.habitloop.integration.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "google_health_accounts", uniqueConstraints = @UniqueConstraint(
        name = "uq_google_health_account", columnNames = {"tenant_id", "user_id"}))
@FilterDef(name = "tenantFilter", parameters = @ParamDef(name = "tenantId", type = UUID.class))
@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")
public class GoogleHealthAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "health_user_id", nullable = false, length = 80)
    private String healthUserId;

    @Column(name = "token_secret_ref", nullable = false, length = 200)
    private String tokenSecretRef;

    @Column(nullable = false, length = 500)
    private String scopes;

    @Column(name = "access_expires_at", nullable = false)
    private OffsetDateTime accessExpiresAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private ConnectionStatus status = ConnectionStatus.CONNECTED;

    @Column(name = "connected_at", nullable = false)
    private OffsetDateTime connectedAt;

    @Column(name = "last_sync_at")
    private OffsetDateTime lastSyncAt;

    @Column(name = "last_synced_date")
    private LocalDate lastSyncedDate;

    @PrePersist
    void onCreate() {
        if (connectedAt == null) {
            connectedAt = OffsetDateTime.now();
        }
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getTenantId() { return tenantId; }
    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
    public UUID getUserId() { return userId; }
    public void setUserId(UUID userId) { this.userId = userId; }
    public String getHealthUserId() { return healthUserId; }
    public void setHealthUserId(String healthUserId) { this.healthUserId = healthUserId; }
    public String getTokenSecretRef() { return tokenSecretRef; }
    public void setTokenSecretRef(String tokenSecretRef) { this.tokenSecretRef = tokenSecretRef; }
    public String getScopes() { return scopes; }
    public void setScopes(String scopes) { this.scopes = scopes; }
    public OffsetDateTime getAccessExpiresAt() { return accessExpiresAt; }
    public void setAccessExpiresAt(OffsetDateTime accessExpiresAt) { this.accessExpiresAt = accessExpiresAt; }
    public ConnectionStatus getStatus() { return status; }
    public void setStatus(ConnectionStatus status) { this.status = status; }
    public OffsetDateTime getConnectedAt() { return connectedAt; }
    public void setConnectedAt(OffsetDateTime connectedAt) { this.connectedAt = connectedAt; }
    public OffsetDateTime getLastSyncAt() { return lastSyncAt; }
    public void setLastSyncAt(OffsetDateTime lastSyncAt) { this.lastSyncAt = lastSyncAt; }
    public LocalDate getLastSyncedDate() { return lastSyncedDate; }
    public void setLastSyncedDate(LocalDate lastSyncedDate) { this.lastSyncedDate = lastSyncedDate; }
}
