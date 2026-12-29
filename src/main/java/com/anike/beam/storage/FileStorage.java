package com.anike.beam.storage;

import java.io.IOException;
import java.io.InputStream;

/**
 * Content storage behind a small interface so a local disk can later be
 * replaced by object storage without touching the transfer service.
 */
public interface FileStorage {

    /**
     * Streams {@code source} to a new object.
     *
     * @return the opaque, URL-safe storage key
     */
    String store(InputStream source) throws IOException;

    /** Opens an object for streaming. The caller closes the stream. */
    InputStream open(String key) throws IOException;

    boolean exists(String key);

    /** Removes an object. Missing objects are ignored. */
    void delete(String key);
}
