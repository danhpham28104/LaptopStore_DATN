package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.PaymentTransaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/** [DEMO-5A-E] Sổ giao dịch – chỉ thêm, không xóa. */
public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, Long> {

    /** Khóa dòng: một khoản chưa khớp đơn không thể được gắn đồng thời cho hai đơn (UNIQUE không chặn được UPDATE). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM PaymentTransaction t WHERE t.transactionId = :txn")
    Optional<PaymentTransaction> findForUpdate(@Param("txn") String transactionId);

    boolean existsByTransactionId(String transactionId);

    List<PaymentTransaction> findByOrderIdOrderByIdAsc(Long orderId);

    Page<PaymentTransaction> findByOrderIdIsNullOrderByIdDesc(Pageable pageable);
}
