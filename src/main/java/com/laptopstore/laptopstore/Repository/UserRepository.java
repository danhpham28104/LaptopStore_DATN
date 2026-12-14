package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.User;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsername(String username);
    Optional<User> findByEmail(String email);
    boolean existsByUsername(String username);
    boolean existsByEmail(String email);

    /** Đếm số người dùng theo tên role */
    long countByRoles_Name(String roleName);

    /** Tìm tài khoản hoạt động để Admin phát voucher (theo tên đăng nhập, họ tên, email hoặc số điện thoại). */
    @Query("""
        SELECT u FROM User u
        WHERE u.isDeleted = false
          AND u.enabled = true
          AND (
            :q IS NULL OR :q = ''
            OR LOWER(u.username) LIKE LOWER(CONCAT('%', :q, '%'))
            OR LOWER(u.fullName) LIKE LOWER(CONCAT('%', :q, '%'))
            OR LOWER(u.email) LIKE LOWER(CONCAT('%', :q, '%'))
            OR (u.phone IS NOT NULL AND LOWER(u.phone) LIKE LOWER(CONCAT('%', :q, '%')))
          )
        ORDER BY u.id DESC
    """)
    List<User> searchActiveRecipients(@Param("q") String keyword, Pageable pageable);
}
