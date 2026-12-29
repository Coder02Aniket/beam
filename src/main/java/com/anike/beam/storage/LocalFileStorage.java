package com.anike.beam.storage;

import com.anike.beam.config.AppProperties;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Local disk storage. Object keys are server-generated UUIDs, never user
 * input, and every path is resolved and checked to stay inside the root.
 */
@Component
public class LocalFileStorage implements FileStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalFileStorage.class);
    private static final Pattern KEY_PATTERN =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final Path root;

    public LocalFileStorage(AppProperties properties) {
        this.root = properties.getStorage().getPath().toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new IllegalStateException("Could not create storage directory " + root, e);
        }
        log.info("Storing relay files in {}", root);
    }

    @Override
    public String store(InputStream source) throws IOException {
        String key = UUID.randomUUID().toString();
        Path target = resolve(key);
        try {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Files.deleteIfExists(target);
            throw e;
        }
        return key;
    }

    @Override
    public InputStream open(String key) throws IOException {
        Path path = resolve(key);
        if (!Files.isRegularFile(path)) {
            throw new java.nio.file.NoSuchFileException("Stored file is missing");
        }
        return Files.newInputStream(path);
    }

    @Override
    public boolean exists(String key) {
        try {
            return Files.isRegularFile(resolve(key));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public void delete(String key) {
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IllegalArgumentException e) {
            log.warn("Refusing to delete file with an invalid storage key");
        } catch (IOException e) {
            log.warn("Could not delete stored file {}: {}", key, e.getMessage());
        }
    }

    /** Resolves a key to a direct child of the storage root. */
    Path resolve(String key) {
        if (key == null || !KEY_PATTERN.matcher(key).matches()) {
            throw new IllegalArgumentException("Invalid storage key");
        }
        Path candidate = root.resolve(key).normalize();
        if (!candidate.getParent().equals(root)) {
            throw new IllegalArgumentException("Storage key escapes the storage root");
        }
        return candidate;
    }

    public Path root() {
        return root;
    }
}
