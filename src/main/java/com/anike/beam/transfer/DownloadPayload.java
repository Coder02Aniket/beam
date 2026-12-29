package com.anike.beam.transfer;

/** Metadata needed to stream a relay file back to an authorized device. */
public record DownloadPayload(
        String storageKey,
        String fileName,
        String contentType,
        long sizeBytes) {
}
