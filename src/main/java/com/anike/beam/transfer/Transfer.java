package com.anike.beam.transfer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * A relay transfer. Direct (WebRTC) transfers never reach the server and are
 * therefore not represented here.
 */
@Entity
@Table(name = "transfers", indexes = {
        @Index(name = "idx_transfers_expires_at", columnList = "expires_at"),
        @Index(name = "idx_transfers_sender", columnList = "sender_device_id")
})
public class Transfer {

    @Id
    @Column(length = 64, nullable = false)
    private String id;

    @Column(name = "sender_device_id", length = 64, nullable = false)
    private String senderDeviceId;

    @Enumerated(EnumType.STRING)
    @Column(length = 16, nullable = false)
    private TransferType type;

    @Column(name = "text_content", length = 200_000)
    private String textContent;

    @Column(name = "file_name", length = 255)
    private String fileName;

    @Column(name = "storage_key", length = 80)
    private String storageKey;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    @Column(name = "content_type", length = 255)
    private String contentType;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    protected Transfer() {
    }

    public Transfer(
            String id,
            String senderDeviceId,
            TransferType type,
            String textContent,
            String fileName,
            String storageKey,
            Long sizeBytes,
            String contentType,
            Instant createdAt,
            Instant expiresAt) {
        this.id = id;
        this.senderDeviceId = senderDeviceId;
        this.type = type;
        this.textContent = textContent;
        this.fileName = fileName;
        this.storageKey = storageKey;
        this.sizeBytes = sizeBytes;
        this.contentType = contentType;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public String getId() {
        return id;
    }

    public String getSenderDeviceId() {
        return senderDeviceId;
    }

    public TransferType getType() {
        return type;
    }

    public String getTextContent() {
        return textContent;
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

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public boolean isExpired(Instant now) {
        return !expiresAt.isAfter(now);
    }
}
