package com.anike.beam.transfer;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransferFileRepository extends JpaRepository<TransferFile, String> {

    List<TransferFile> findByTransferIdOrderByPositionAsc(String transferId);

    @Modifying
    @Query("delete from TransferFile f where f.transferId = :transferId")
    int deleteByTransferId(@Param("transferId") String transferId);
}
