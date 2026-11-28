package com.doconsult.server.service;

import com.doconsult.server.exception.BadRequestException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

@Service
public class FileStorageService {

    private final Path fileStorageLocation;

    public FileStorageService(@Value("${app.file.upload-dir:./uploads}") String uploadDir) {
        this.fileStorageLocation = Paths.get(uploadDir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.fileStorageLocation);
        } catch (Exception ex) {
            throw new RuntimeException("Could not create upload directory", ex);
        }
    }

    public String storeFile(MultipartFile file, String subDir) {
        String originalFileName = file.getOriginalFilename();
        if (originalFileName == null || originalFileName.contains("..")) {
            throw new BadRequestException("Invalid file name");
        }

        String fileExtension = "";
        int dotIndex = originalFileName.lastIndexOf('.');
        if (dotIndex > 0) {
            fileExtension = originalFileName.substring(dotIndex);
        }

        String newFileName = UUID.randomUUID().toString() + fileExtension;

        try {
            Path targetDir = resolveInside(subDir);
            Files.createDirectories(targetDir);

            Path targetLocation = targetDir.resolve(newFileName);
            Files.copy(file.getInputStream(), targetLocation, StandardCopyOption.REPLACE_EXISTING);

            return subDir + "/" + newFileName;
        } catch (IOException ex) {
            throw new RuntimeException("Could not store file", ex);
        }
    }

    // Rejects paths that escape the upload directory (e.g. "../")
    private Path resolveInside(String relative) {
        Path path = this.fileStorageLocation.resolve(relative).normalize();
        if (!path.startsWith(this.fileStorageLocation)) {
            throw new BadRequestException("Invalid file path");
        }
        return path;
    }

    public byte[] loadFile(String filePath) {
        try {
            Path file = resolveInside(filePath);
            return Files.readAllBytes(file);
        } catch (IOException ex) {
            throw new RuntimeException("Could not read file", ex);
        }
    }

    public void deleteFile(String filePath) {
        try {
            Path file = resolveInside(filePath);
            Files.deleteIfExists(file);
        } catch (IOException ex) {
            throw new RuntimeException("Could not delete file", ex);
        }
    }
}
