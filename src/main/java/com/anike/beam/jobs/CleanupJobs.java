package com.anike.beam.jobs;

import com.anike.beam.device.DeviceService;
import com.anike.beam.transfer.TransferService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Periodic housekeeping for expired relay transfers and long-gone devices. */
@Component
public class CleanupJobs {

    private static final Logger log = LoggerFactory.getLogger(CleanupJobs.class);

    private final TransferService transferService;
    private final DeviceService deviceService;

    public CleanupJobs(TransferService transferService, DeviceService deviceService) {
        this.transferService = transferService;
        this.deviceService = deviceService;
    }

    @Scheduled(
            fixedDelayString = "${app.transfer.cleanup-interval-ms:300000}",
            initialDelayString = "${app.transfer.cleanup-initial-delay-ms:60000}")
    public void cleanExpiredTransfers() {
        try {
            transferService.cleanupExpired();
        } catch (RuntimeException e) {
            log.warn("Expired-transfer cleanup failed", e);
        }
    }

    @Scheduled(
            fixedDelayString = "${app.device.cleanup-interval-ms:900000}",
            initialDelayString = "${app.device.cleanup-initial-delay-ms:120000}")
    public void cleanStaleDevices() {
        try {
            deviceService.cleanupStaleDevices();
        } catch (RuntimeException e) {
            log.warn("Stale-device cleanup failed", e);
        }
    }
}
