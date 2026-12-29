package com.anike.beam.transfer;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface TransferRepository extends JpaRepository<Transfer, String> {

    List<Transfer> findByExpiresAtLessThanEqualOrderByExpiresAtAsc(Instant now);

    /** Test/maintenance hook to age a transfer without sleeping. */
    @Modifying
    @Transactional
    @Query("update Transfer t set t.expiresAt = :expiresAt where t.id = :id")
    int updateExpiry(@Param("id") String id, @Param("expiresAt") Instant expiresAt);
}
