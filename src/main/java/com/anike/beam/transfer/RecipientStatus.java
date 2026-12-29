package com.anike.beam.transfer;

public enum RecipientStatus {
    /** Queued; the recipient has not been notified or collected it yet. */
    PENDING,
    /** The recipient was notified or has opened the item in their inbox. */
    NOTIFIED,
    /** The recipient downloaded the file or acknowledged the text. */
    DOWNLOADED,
    /** Delivery failed. */
    FAILED,
    /** The relay copy reached its expiry time. */
    EXPIRED
}
