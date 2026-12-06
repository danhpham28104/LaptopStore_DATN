package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Service.BrandService;
import com.laptopstore.laptopstore.entity.Brand;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Optional;

@RestController
@RequestMapping("/api/brand")
public class BrandController {

    @Autowired
    private BrandService brandService;

    @GetMapping
    public List<Brand> getAllBrands() {
        return brandService.getAllBrands();
    }




    @GetMapping("/{id}")
    public Optional<Brand> getBrandById(@PathVariable Long id) {
        return brandService.getById(id);
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'WAREHOUSE')")
    @PostMapping
    public Brand createBrand(@RequestBody Brand brand) {
        return brandService.save(brand);
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'WAREHOUSE')")
    @PutMapping("/{id}")
    public Brand updateBrand(@PathVariable Long id, @RequestBody Brand updated) {
        return brandService.getById(id)
                .map(b -> {
                    b.setName(updated.getName());
                    return brandService.save(b);
                })
                .orElseThrow(() -> new RuntimeException("Brand not found"));
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'WAREHOUSE')")
    @DeleteMapping("/{id}")
    public void deleteBrand(@PathVariable Long id) {
        brandService.delete(id);
    }
}
