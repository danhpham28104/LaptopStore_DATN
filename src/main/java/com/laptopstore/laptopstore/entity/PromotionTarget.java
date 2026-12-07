package com.laptopstore.laptopstore.entity;

import com.laptopstore.laptopstore.enums.PromotionTargetType;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Objects;

/** [DEMO-5A] Một sản phẩm hoặc danh mục được hưởng khuyến mãi. Bất biến; không khóa ngoại tới product/category. */
@Embeddable
public class PromotionTarget {

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "target_type", nullable = false, length = 20)
    private PromotionTargetType type;

    @Column(name = "target_id", nullable = false)
    private Long targetId;

    protected PromotionTarget() {
    }

    public PromotionTarget(PromotionTargetType type, Long targetId) {
        this.type = Objects.requireNonNull(type);
        this.targetId = Objects.requireNonNull(targetId);
    }

    public PromotionTargetType getType() { return type; }
    public Long getTargetId() { return targetId; }

    @Override
    public boolean equals(Object o) {
        return o instanceof PromotionTarget t && type == t.type && Objects.equals(targetId, t.targetId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, targetId);
    }
}
