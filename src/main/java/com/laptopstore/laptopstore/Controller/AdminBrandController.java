package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Repository.BrandRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Service.BrandService;
import com.laptopstore.laptopstore.Service.FileUploadService;
import com.laptopstore.laptopstore.entity.Brand;
import com.laptopstore.laptopstore.entity.Product;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@Controller
@RequestMapping("/admin/brands")
public class AdminBrandController {

    @Autowired
    private BrandService brandService;

    @Autowired
    private BrandRepository brandRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private FileUploadService fileUploadService;

    @GetMapping
    public String listBrands(Model model) {
        model.addAttribute("brands", brandService.getAllBrands());
        model.addAttribute("active", "brands");
        model.addAttribute("pageTitle", "Quản lý Thương hiệu - LaptopStore Admin");
        return "admin/brands";
    }

    @PostMapping("/add")
    public String addBrand(
            @RequestParam String name,
            @RequestParam(required = false) String description,
            @RequestParam(required = false) MultipartFile logoFile
    ) throws IOException {
        String cleanName = name != null ? name.trim() : "";
        if (cleanName.isEmpty()) {
            return "redirect:/admin/brands?error=empty";
        }
        if (brandRepository.existsByName(cleanName)) {
            return "redirect:/admin/brands?error=exists";
        }

        Brand brand = new Brand();
        brand.setName(cleanName);
        brand.setDescription(description);

        if (logoFile != null && !logoFile.isEmpty()) {
            try {
                brand.setLogo(fileUploadService.saveBrandLogo(logoFile));
            } catch (IllegalArgumentException ex) {
                return "redirect:/admin/brands?error=invalid_file";
            }
        }

        brandService.save(brand);
        return "redirect:/admin/brands?success=added";
    }

    /**
     * SỬA BRAND
     */
    @PostMapping("/edit/{id}")
    public String editBrand(
            @PathVariable Long id,
            @RequestParam String name,
            @RequestParam(required = false) String description,
            @RequestParam(required = false) MultipartFile logoFile,
            @RequestParam(defaultValue = "true") boolean active
    ) throws IOException {
        Brand brand = brandService.getById(id).orElse(null);
        if (brand == null) return "redirect:/admin/brands?error=notfound";

        String cleanName = name != null ? name.trim() : "";
        if (cleanName.isEmpty()) {
            return "redirect:/admin/brands?error=empty";
        }
        if (!brand.getName().equals(cleanName) && brandRepository.existsByName(cleanName)) {
            return "redirect:/admin/brands?error=exists";
        }

        brand.setName(cleanName);
        brand.setDescription(description);
        brand.setActive(active);

        // Chỉ cập nhật logo khi người dùng thực sự chọn tệp mới (tránh xóa trắng logo cũ)
        if (logoFile != null && !logoFile.isEmpty()) {
            try {
                brand.setLogo(fileUploadService.saveBrandLogo(logoFile));
            } catch (IllegalArgumentException ex) {
                return "redirect:/admin/brands?error=invalid_file";
            }
        }

        brandService.save(brand);
        return "redirect:/admin/brands?success=updated";
    }

    /**
     * XÓA BRAND (kiểm tra sản phẩm liên kết trước khi xóa để tránh lỗi 500 khóa ngoại)
     */
    @PostMapping("/delete/{id}")
    public String deleteBrand(@PathVariable Long id) {
        List<Product> linkedProducts = productRepository.findByBrand_Id(id);
        if (linkedProducts != null && !linkedProducts.isEmpty()) {
            return "redirect:/admin/brands?error=in_use";
        }
        brandService.delete(id);
        return "redirect:/admin/brands?success=deleted";
    }
}
