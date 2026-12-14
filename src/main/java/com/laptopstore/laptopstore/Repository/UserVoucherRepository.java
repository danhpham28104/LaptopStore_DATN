package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.UserVoucher;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface UserVoucherRepository extends JpaRepository<UserVoucher, Long> {

    @Query("SELECT uv FROM UserVoucher uv JOIN FETCH uv.voucher WHERE uv.user.id = :userId ORDER BY uv.assignedAt DESC, uv.id DESC")
    List<UserVoucher> findAllByUserIdWithVoucher(@Param("userId") Long userId);

    @Query("SELECT uv FROM UserVoucher uv JOIN FETCH uv.user WHERE uv.voucher.id = :voucherId ORDER BY uv.assignedAt DESC, uv.id DESC")
    List<UserVoucher> findAllByVoucherIdWithUser(@Param("voucherId") Long voucherId);

    @Query("SELECT uv.voucher.id, COUNT(uv) FROM UserVoucher uv GROUP BY uv.voucher.id")
    List<Object[]> countGroupedByVoucherId();

    long countByVoucher_Id(Long voucherId);

    boolean existsByUser_IdAndVoucher_Id(Long userId, Long voucherId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    void deleteByVoucher_Id(Long voucherId);
}
