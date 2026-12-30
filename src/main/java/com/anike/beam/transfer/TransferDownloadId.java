package com.anike.beam.transfer;

import java.io.Serializable;
import java.util.Objects;

public class TransferDownloadId implements Serializable {

    private String transferId;
    private String deviceId;
    private String fileId;

    public TransferDownloadId() {
    }

    public TransferDownloadId(String transferId, String deviceId, String fileId) {
        this.transferId = transferId;
        this.deviceId = deviceId;
        this.fileId = fileId;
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

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof TransferDownloadId that)) {
            return false;
        }
        return Objects.equals(transferId, that.transferId)
                && Objects.equals(deviceId, that.deviceId)
                && Objects.equals(fileId, that.fileId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(transferId, deviceId, fileId);
    }
}
