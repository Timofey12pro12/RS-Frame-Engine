package com.rs.frameengine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Bounded, checksum-verified storage for the optional RIFE model artifact.
 *
 * Call downloadOrVerify() only from a background worker. This class does not
 * start downloads automatically and never runs from a Minecraft render hook.
 * The expected SHA-256 must come from a separately verified model manifest;
 * a hash for a different checkpoint/export must never be reused.
 */
public final class RifeModelStore {
    public static final String MODEL_FILE_NAME = "RIFE-4.25-Lite-fp32.tflite";
    public static final String MODEL_SOURCE =
            "https://huggingface.co/litert-community/RIFE-4.25-Lite/resolve/main/"
                    + MODEL_FILE_NAME;
    public static final String MODEL_LICENSE = "MIT";
    public static final String CHECKSUM_SOURCE =
            "https://huggingface.co/litert-community/RIFE-4.25-Lite/resolve/main/SHA256SUMS";
    public static final long MAX_MODEL_BYTES = 32L * 1024L * 1024L;
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int BUFFER_BYTES = 64 * 1024;

    public record VerifiedArtifact(Path path, String sha256) {}

    private RifeModelStore() {}

    /**
     * Fetches the publisher's SHA256SUMS manifest over HTTPS, extracts only the
     * exact RIFE TFLite filename, then downloads and verifies that artifact.
     * The manifest is bounded and never treated as executable content.
     */
    public static VerifiedArtifact downloadLatestOrVerify(Path directory) throws IOException {
        String expected = fetchPublishedSha256();
        return new VerifiedArtifact(downloadOrVerify(directory, expected), expected);
    }

    private static String fetchPublishedSha256() throws IOException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(CHECKSUM_SOURCE).toURL().openConnection();
            connection.setInstanceFollowRedirects(true);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "RS-Frame-Engine/0.1");
            connection.setRequestProperty("Accept", "text/plain");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("RIFE checksum manifest returned HTTP " + connection.getResponseCode());
            }
            if (!"https".equalsIgnoreCase(connection.getURL().getProtocol())) {
                throw new IOException("RIFE checksum manifest redirected away from HTTPS");
            }
            if (connection.getContentLengthLong() > 16L * 1024L) {
                throw new IOException("RIFE checksum manifest is unexpectedly large");
            }
            StringBuilder manifest = new StringBuilder();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (manifest.length() + read > 16 * 1024) {
                        throw new IOException("RIFE checksum manifest exceeded its size limit");
                    }
                    manifest.append(new String(buffer, 0, read, java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            String expectedName = MODEL_FILE_NAME;
            for (String line : manifest.toString().split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                String[] parts = trimmed.split("\\s+", 2);
                if (parts.length == 2 && parts[1].replaceFirst("^\\*", "").equals(expectedName)) {
                    return normalizeSha256(parts[0]);
                }
            }
            throw new IOException("Publisher manifest does not contain " + expectedName);
        } catch (RuntimeException failure) {
            throw new IOException("Could not read the RIFE checksum manifest", failure);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /**
     * Verifies an existing model or downloads it to a temporary file, verifies
     * the exact SHA-256, and atomically replaces the destination.
     *
     * @param directory app/launcher-owned model directory
     * @param expectedSha256 trusted 64-character SHA-256 for the converted
     *                       RIFE-4.25-Lite-fp32.tflite file (not source archive)
     * @return verified model path
     */
    public static synchronized Path downloadOrVerify(Path directory, String expectedSha256)
            throws IOException {
        Objects.requireNonNull(directory, "directory");
        String expected = normalizeSha256(expectedSha256);
        Files.createDirectories(directory);
        Path destination = directory.resolve(MODEL_FILE_NAME);
        Path temporary = directory.resolve(MODEL_FILE_NAME + ".part");

        if (Files.isRegularFile(destination)
                && Files.size(destination) <= MAX_MODEL_BYTES
                && expected.equals(sha256(destination))) {
            return destination;
        }

        // Keep any previous file untouched until the replacement is fully verified.
        Files.deleteIfExists(temporary);

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(MODEL_SOURCE).toURL().openConnection();
            connection.setInstanceFollowRedirects(true);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "RS-Frame-Engine/0.1");
            connection.setRequestProperty("Accept", "application/octet-stream");

            int response = connection.getResponseCode();
            if (response != HttpURLConnection.HTTP_OK) {
                throw new IOException("Model server returned HTTP " + response);
            }
            if (!"https".equalsIgnoreCase(connection.getURL().getProtocol())) {
                throw new IOException("Model download redirected away from HTTPS");
            }
            long declaredLength = connection.getContentLengthLong();
            if (declaredLength > MAX_MODEL_BYTES) {
                throw new IOException("RIFE model exceeds the 32 MiB download limit");
            }

            MessageDigest digest = newSha256();
            long total = 0L;
            try (InputStream input = connection.getInputStream();
                 OutputStream output = Files.newOutputStream(temporary)) {
                byte[] buffer = new byte[BUFFER_BYTES];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    total += read;
                    if (total > MAX_MODEL_BYTES) {
                        throw new IOException("RIFE model exceeded the 32 MiB download limit");
                    }
                    digest.update(buffer, 0, read);
                    output.write(buffer, 0, read);
                }
            }

            if (total == 0L || (declaredLength >= 0L && total != declaredLength)) {
                throw new IOException("RIFE model download is incomplete");
            }
            String actual = HexFormat.of().formatHex(digest.digest());
            if (!expected.equals(actual)) {
                throw new IOException("RIFE model SHA-256 mismatch; downloaded file rejected");
            }

            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
            return destination;
        } catch (RuntimeException failure) {
            throw new IOException("Invalid RIFE model download configuration", failure);
        } finally {
            if (connection != null) connection.disconnect();
            Files.deleteIfExists(temporary);
        }
    }

    public static boolean isVerified(Path model, String expectedSha256) throws IOException {
        if (model == null || !Files.isRegularFile(model)) return false;
        long size = Files.size(model);
        return size > 0L && size <= MAX_MODEL_BYTES
                && normalizeSha256(expectedSha256).equals(sha256(model));
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest digest = newSha256();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[BUFFER_BYTES];
            int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", impossible);
        }
    }

    private static String normalizeSha256(String value) {
        if (value == null || !value.matches("(?i)[0-9a-f]{64}")) {
            throw new IllegalArgumentException("A verified 64-character model SHA-256 is required");
        }
        return value.toLowerCase(java.util.Locale.ROOT);
    }
}
