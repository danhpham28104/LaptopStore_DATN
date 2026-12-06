package com.laptopstore.laptopstore.Service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Dịch vụ lưu trữ ảnh tải lên an toàn:
 * - Kiểm tra phần mở rộng hợp lệ (.jpg, .jpeg, .png, .webp, .gif) và Content-Type.
 * - Chống Path Traversal bằng cách chuẩn hóa tên tệp và kiểm tra đường dẫn đích.
 * - Lưu vào thư mục uploads/ ngoài classpath để hoạt động ổn định cả khi chạy dev lẫn JAR.
 */
@Service
public class FileUploadService {

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(".jpg", ".jpeg", ".png", ".webp", ".gif");

    @Value("${app.upload.dir:uploads}")
    private String uploadRootDir;

    /**
     * Lưu ảnh sản phẩm vào uploads/products/ và trả về URL công khai (/images/products/<filename>).
     */
    public String saveProductImage(MultipartFile file) throws IOException {
        String savedName = saveImageToSubdir(file, "products");
        return savedName != null ? "/images/products/" + savedName : null;
    }

    /**
     * Lưu logo thương hiệu vào uploads/brands/ và trả về tên tệp (<filename>)
     * tương thích với mẫu hiển thị @{'/images/brands/' + ${b.logo}} trên toàn hệ thống.
     */
    public String saveBrandLogo(MultipartFile file) throws IOException {
        return saveImageToSubdir(file, "brands");
    }

    private String saveImageToSubdir(MultipartFile file, String subDir) throws IOException {
        if (file == null || file.isEmpty()) {
            return null;
        }

        String originalName = file.getOriginalFilename();
        if (originalName == null || originalName.isBlank()) {
            throw new IllegalArgumentException("Tên tệp ảnh không hợp lệ.");
        }

        // Chống Path Traversal: chỉ lấy phần tên tệp cuối cùng
        String baseName = Paths.get(originalName).getFileName().toString().trim();
        int dotIdx = baseName.lastIndexOf('.');
        if (dotIdx < 0) {
            throw new IllegalArgumentException("Tệp tải lên phải có phần mở rộng ảnh hợp lệ (.jpg, .png, .webp, .gif).");
        }

        String ext = baseName.substring(dotIdx).toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("Định dạng tệp '" + ext + "' không được hỗ trợ. Chỉ chấp nhận JPG, JPEG, PNG, WEBP, GIF.");
        }

        String contentType = file.getContentType();
        if (contentType != null && !contentType.isBlank() && !contentType.toLowerCase(Locale.ROOT).startsWith("image/")) {
            throw new IllegalArgumentException("Nội dung tệp tải lên không phải là hình ảnh hợp lệ.");
        }

        String stem = baseName.substring(0, dotIdx).replaceAll("[^a-zA-Z0-9_-]", "_");
        if (stem.isBlank()) {
            stem = "img";
        }
        if (stem.length() > 40) {
            stem = stem.substring(0, 40);
        }

        String safeFileName = System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8) + "_" + stem + ext;

        Path targetDir = Paths.get(uploadRootDir, subDir).toAbsolutePath().normalize();
        Files.createDirectories(targetDir);

        Path targetPath = targetDir.resolve(safeFileName).normalize();
        if (!targetPath.startsWith(targetDir)) {
            throw new IllegalArgumentException("Đường dẫn lưu tệp không hợp lệ.");
        }

        Files.copy(file.getInputStream(), targetPath, StandardCopyOption.REPLACE_EXISTING);
        return safeFileName;
    }
}
