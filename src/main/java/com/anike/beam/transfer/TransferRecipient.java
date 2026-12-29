package com.anike.beam.transfer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;

/** Per-device delivery state for a relay transfer. */
@Entity
@Table(name = "transfer_recipients", indexes = {
        @Index(name = "idx_recipients_device", columnList = "device_id"),
        @Index(name = "idx_recipients_transfer", columnList = "transfer_id")
})
@IdClass(TransferRecipientId.class)
public class TransferRecipient {

    @Id
    @Column(name = "transfer_id", length = 64, nullable = false)
    private String transferId;

    @Id
    @Column(name = "device_id", length = 64, nullable = false)
    private String deviceId;

    @Enumerated(EnumType.STRING)
    @Column(length = 16, nullable = false)
    private Transport transport;

    @Enumerated(EnumType.STRING)
    @Column(length = 16, nullable = false)
    private RecipientStatus status;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected TransferRecipient() {
    }

    public TransferRecipient(
            String transferId,
            String deviceId,
            Transport transport,
            RecipientStatus status,
            Instant updatedAt) {
        this.transferId = transferId;
        this.deviceId = deviceId;
        this.transport = transport;
        this.status = status;
        this.updatedAt = updatedAt;
    }

    public String getTransferId() {
        return transferId;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public Transport getTransport() {
        return transport;
    }

    public RecipientStatus getStatus() {
        return status;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setStatus(RecipientStatus status) {
        this.status = status;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
