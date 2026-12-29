package com.anike.beam.transfer;

import java.io.Serializable;
import java.util.Objects;

public class TransferRecipientId implements Serializable {

    private String transferId;
    private String deviceId;

    public TransferRecipientId() {
    }

    public TransferRecipientId(String transferId, String deviceId) {
        this.transferId = transferId;
        this.deviceId = deviceId;
    }

    public String getTransferId() {
        return transferId;
    }

    public String getDeviceId() {
        return deviceId;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof TransferRecipientId that)) {
            return false;
        }
        return Objects.equals(transferId, that.transferId) && Objects.equals(deviceId, that.deviceId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(transferId, deviceId);
    }
}
