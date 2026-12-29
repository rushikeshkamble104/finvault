package com.finvault.storage;

import com.finvault.config.AppProperties;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Service
public class VaultStorageService {

    private final Path rootPath;

    public VaultStorageService(AppProperties properties) {
        this.rootPath = Path.of(properties.storageRoot()).toAbsolutePath().normalize();
    }

    public Path getRootPath() throws IOException {
        Files.createDirectories(rootPath);
        return rootPath;
    }

    public Path assertInsideRoot(Path candidate) throws IOException {
        if (candidate == null) {
            throw new IllegalArgumentException("File path is missing");
        }
        Path root = getRootPath().toRealPath();
        Path normalized = candidate.toAbsolutePath().normalize();
        Path resolved = Files.exists(normalized) ? normalized.toRealPath() : normalized;
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("Path escapes FinVault storage root");
        }
        return resolved;
    }

    public Path resolveStatementDir(String bankName, String productName, String periodYm) throws IOException {
        Path target = getRootPath()
                .resolve(sanitizeSegment(bankName))
                .resolve(sanitizeSegment(productName))
                .resolve(sanitizeSegment(periodYm))
                .normalize();
        if (!target.startsWith(rootPath)) {
            throw new IllegalArgumentException("Resolved path escapes vault root");
        }
        Files.createDirectories(target);
        return target;
    }

    public Path resolveLockedStagingDir(String bankName, String productName, String periodYm) throws IOException {
        Path target = getRootPath()
                .resolve("_locked")
                .resolve(sanitizeSegment(bankName))
                .resolve(sanitizeSegment(productName))
                .resolve(sanitizeSegment(periodYm))
                .normalize();
        if (!target.startsWith(rootPath)) {
            throw new IllegalArgumentException("Resolved path escapes vault root");
        }
        Files.createDirectories(target);
        return target;
    }

    private String sanitizeSegment(String value) {
        return value == null ? "Unknown" : value.trim().replaceAll("[^a-zA-Z0-9_-]", "_");
    }
}
