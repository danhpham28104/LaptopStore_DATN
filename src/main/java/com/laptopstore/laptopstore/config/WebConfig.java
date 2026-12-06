package com.laptopstore.laptopstore.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Cấu hình phục vụ ảnh tĩnh từ cả thư mục uploads/ (ảnh mới tải lên lúc chạy)
 * và classpath:/static/images/ (ảnh mẫu có sẵn).
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Value("${app.upload.dir:uploads}")
    private String uploadRootDir;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path uploadRoot = Paths.get(uploadRootDir).toAbsolutePath().normalize();
        String productsLocation = uploadRoot.resolve("products").toUri().toString();
        String brandsLocation = uploadRoot.resolve("brands").toUri().toString();

        registry.addResourceHandler("/images/products/**")
                .addResourceLocations(productsLocation, "classpath:/static/images/products/");

        registry.addResourceHandler("/images/brands/**")
                .addResourceLocations(brandsLocation, "classpath:/static/images/brands/");
    }
}
