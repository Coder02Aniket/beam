package com.anike.beam.transfer;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransferDownloadRepository extends JpaRepository<TransferDownload, TransferDownloadId> {

    List<TransferDownload> findByTransferIdAndDeviceId(String transferId, String deviceId);

    @Modifying
    @Query("delete from TransferDownload d where d.transferId = :transferId")
    int deleteByTransferId(@Param("transferId") String transferId);
}
