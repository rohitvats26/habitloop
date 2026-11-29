package com.habitloop.integration.repository;

import com.habitloop.integration.entity.ConnectionStatus;
import com.habitloop.integration.entity.GoogleHealthAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GoogleHealthAccountRepository extends JpaRepository<GoogleHealthAccount, UUID> {

    Optional<GoogleHealthAccount> findByUserIdAndTenantId(UUID userId, UUID tenantId);

    List<GoogleHealthAccount> findByStatus(ConnectionStatus status);

    List<GoogleHealthAccount> findByHealthUserIdAndStatus(String healthUserId, ConnectionStatus status);
}
