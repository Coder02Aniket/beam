package com.anike.beam.transfer;

/** One file inside a transfer, as exposed to authorized clients. */
public record TransferFileDto(
        String id,
        String fileName,
        long sizeBytes,
        String contentType) {
}
