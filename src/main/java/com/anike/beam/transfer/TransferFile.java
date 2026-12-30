package com.anike.beam.transfer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * One stored file belonging to a relay file transfer. Each file has its own
 * opaque storage key and position within the transfer.
 */
@Entity
@Table(name = "transfer_files", indexes = {
        @Index(name = "idx_transfer_files_transfer", columnList = "transfer_id")
})
public class TransferFile {

    @Id
    @Column(length = 64, nullable = false)
    private String id;

    @Column(name = "transfer_id", length = 64, nullable = false)
    private String transferId;

    @Column(nullable = false)
    private int position;

    @Column(name = "file_name", length = 255, nullable = false)
    private String fileName;

    @Column(name = "storage_key", length = 80, nullable = false)
    private String storageKey;

    @Column(name = "size_bytes", nullable = false)
    private Long sizeBytes;

    @Column(name = "content_type", length = 255, nullable = false)
    private String contentType;

    protected TransferFile() {
    }

    public TransferFile(
            String id,
            String transferId,
            int position,
            String fileName,
            String storageKey,
            Long sizeBytes,
            String contentType) {
        this.id = id;
        this.transferId = transferId;
        this.position = position;
        this.fileName = fileName;
        this.storageKey = storageKey;
        this.sizeBytes = sizeBytes;
        this.contentType = contentType;
    }

    public String getId() {
        return id;
    }

    public String getTransferId() {
        return transferId;
    }

    public int getPosition() {
        return position;
    }

    public String getFileName() {
        return fileName;
    }

    public String getStorageKey() {
        return storageKey;
    }

    public Long getSizeBytes() {
        return sizeBytes;
    }

    public String getContentType() {
        return contentType;
    }
}
