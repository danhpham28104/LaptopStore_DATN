package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.ReturnRequest;
import com.laptopstore.laptopstore.enums.ReturnStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ReturnRequestRepository extends JpaRepository<ReturnRequest, Long> {
    Optional<ReturnRequest> findByOrder_Id(Long orderId);

    /** [DEMO-4A] Khóa yêu cầu đổi trả khi duyệt/từ chối để chống xử lý trùng (bấm 2 lần, 2 Admin cùng lúc). */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT r FROM ReturnRequest r WHERE r.id = :id")
    Optional<ReturnRequest> findByIdForUpdate(@org.springframework.data.repository.query.Param("id") Long id);
    List<ReturnRequest> findByUser_Id(Long userId);
    List<ReturnRequest> findByStatus(ReturnStatus status);
    List<ReturnRequest> findAllByOrderByCreatedAtDesc();
}
