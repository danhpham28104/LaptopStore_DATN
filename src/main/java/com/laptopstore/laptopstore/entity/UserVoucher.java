package com.laptopstore.laptopstore.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * [DEMO-5C-1A] Ví voucher của tài khoản: xác định quyền sở hữu thực tế của người dùng đối với một voucher.
 *
 * <p>Một cặp {@code (user_id, voucher_id)} chỉ tồn tại tối đa một dòng.</p>
 */
@Entity
@Table(
        name = "user_voucher",
        uniqueConstraints = @UniqueConstraint(name = "uk_user_voucher_user_voucher", columnNames = {"user_id", "voucher_id"}),
        indexes = @Index(name = "idx_user_voucher_user", columnList = "user_id")
)
public class UserVoucher {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "voucher_id", nullable = false)
    private Voucher voucher;

    @Column(name = "assigned_at", nullable = false, updatable = false)
    private LocalDateTime assignedAt;

    public UserVoucher() {
    }

    public UserVoucher(User user, Voucher voucher) {
        this.user = user;
        this.voucher = voucher;
        this.assignedAt = LocalDateTime.now();
    }

    @PrePersist
    public void prePersist() {
        if (this.assignedAt == null) {
            this.assignedAt = LocalDateTime.now();
        }
    }

    public Long getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public void setUser(User user) {
        this.user = user;
    }

    public Voucher getVoucher() {
        return voucher;
    }

    public void setVoucher(Voucher voucher) {
        this.voucher = voucher;
    }

    public LocalDateTime getAssignedAt() {
        return assignedAt;
    }

    public void setAssignedAt(LocalDateTime assignedAt) {
        this.assignedAt = assignedAt;
    }
}
