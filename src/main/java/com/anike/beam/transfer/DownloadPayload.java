package com.anike.beam.transfer;

/**
 * Metadata needed to stream a relay file back to an authorized device.
 * {@code delivered} is true when this download completed every file for the
 * recipient (or the recipient was already marked as delivered).
 */
public record DownloadPayload(
        String storageKey,
        String fileName,
        String contentType,
        long sizeBytes,
        boolean delivered) {
}
