package com.anike.beam.transfer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Records that a recipient has fetched one file of a relay transfer. A
 * recipient's delivery row flips to DOWNLOADED once every file is covered.
 */
@Entity
@Table(name = "transfer_downloads", indexes = {
        @Index(name = "idx_transfer_downloads_transfer", columnList = "transfer_id"),
        @Index(name = "idx_transfer_downloads_device", columnList = "device_id")
})
@IdClass(TransferDownloadId.class)
public class TransferDownload {

    @Id
    @Column(name = "transfer_id", length = 64, nullable = false)
    private String transferId;

    @Id
    @Column(name = "device_id", length = 64, nullable = false)
    private String deviceId;

    @Id
    @Column(name = "file_id", length = 64, nullable = false)
    private String fileId;

    @Column(name = "downloaded_at", nullable = false)
    private Instant downloadedAt;

    protected TransferDownload() {
    }

    public TransferDownload(String transferId, String deviceId, String fileId, Instant downloadedAt) {
        this.transferId = transferId;
        this.deviceId = deviceId;
        this.fileId = fileId;
        this.downloadedAt = downloadedAt;
    }

    public String getTransferId() {
        return transferId;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public String getFileId() {
        return fileId;
    }

    public Instant getDownloadedAt() {
        return downloadedAt;
    }
}
