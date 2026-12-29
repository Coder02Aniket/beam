package com.anike.beam.web;

import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Serves the PWA manifest with the standard application/manifest+json type.
 * Tomcat does not map the .webmanifest extension on every platform.
 */
@RestController
public class ManifestController {

    private static final MediaType MANIFEST_MEDIA_TYPE = MediaType.parseMediaType("application/manifest+json");
    private static final ClassPathResource MANIFEST = new ClassPathResource("static/manifest.webmanifest");

    @GetMapping("/manifest.webmanifest")
    public ResponseEntity<byte[]> manifest() {
        if (!MANIFEST.exists()) {
            throw ApiException.notFound("NOT_FOUND", "The manifest is not available.");
        }
        try {
            byte[] bytes = MANIFEST.getContentAsByteArray();
            return ResponseEntity.ok()
                    .contentType(new MediaType(MANIFEST_MEDIA_TYPE, StandardCharsets.UTF_8))
                    .cacheControl(CacheControl.noCache())
                    .body(bytes);
        } catch (java.io.IOException e) {
            throw new ApiException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR,
                    "MANIFEST_UNAVAILABLE", "The manifest could not be read.");
        }
    }
}
