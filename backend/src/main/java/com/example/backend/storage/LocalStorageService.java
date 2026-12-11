package com.example.backend.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

@Service
public class LocalStorageService {

    private final Path rootPath;

    public LocalStorageService(@Value("${app.storage.root-dir}") String rootDir) throws IOException {
        this.rootPath = Paths.get(rootDir).toAbsolutePath().normalize();
        Files.createDirectories(this.rootPath);
    }

    public void save(String storageKey, InputStream inputStream) throws IOException {
        Path target = resolveSafePath(storageKey);
        Files.createDirectories(target.getParent());
        Files.copy(inputStream, target, StandardCopyOption.REPLACE_EXISTING);
    }

    public Resource loadAsResource(String storageKey) throws IOException {
        Path target = resolveSafePath(storageKey);
        if (!Files.exists(target) || !Files.isRegularFile(target)) {
            throw new IOException("Stored file not found for key: " + storageKey);
        }
        return new InputStreamResource(Files.newInputStream(target));
    }

    private Path resolveSafePath(String storageKey) {
        Path resolved = rootPath.resolve(storageKey).normalize();
        if (!resolved.startsWith(rootPath)) {
            throw new IllegalArgumentException("Invalid storage key path");
        }
        return resolved;
    }

    public OutputStream openOutputStream(String storageKey) throws IOException {
        Path target = resolveSafePath(storageKey);
        Files.createDirectories(target.getParent());
        return Files.newOutputStream(target);
    }
}