package com.anike.beam.transfer;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransferRecipientRepository extends JpaRepository<TransferRecipient, TransferRecipientId> {

    List<TransferRecipient> findByTransferId(String transferId);

    List<TransferRecipient> findByDeviceId(String deviceId);

    Optional<TransferRecipient> findByTransferIdAndDeviceId(String transferId, String deviceId);

    @Modifying
    @Query("delete from TransferRecipient r where r.transferId = :transferId")
    int deleteByTransferId(@Param("transferId") String transferId);
}
