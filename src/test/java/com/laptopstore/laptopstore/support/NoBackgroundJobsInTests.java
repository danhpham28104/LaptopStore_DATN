package com.laptopstore.laptopstore.support;

import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.config.TaskManagementConfigUtils;

/**
 * [DEMO-5A hardening] Tắt tác vụ định kỳ KHI CHẠY TEST (được quét tự động vì nằm trong gói của ứng dụng).
 *
 * <p>Nhiều Spring context được JUnit giữ lại cùng trỏ vào một database test; bộ quét 60 giây của chúng hủy đơn quá hạn do test khác
 * vừa tạo, làm test trượt ngẫu nhiên (bằng chứng: Demo5ALockTimeoutTest.t01 thấy thêm một StockLog do luồng {@code scheduling-1}).
 * Các test cần quét quá hạn gọi thẳng {@code cleanupOverduePayments()} / {@code releaseExpiredReservations()}.</p>
 */
@Configuration
class NoBackgroundJobsInTests {

    @Bean
    static BeanDefinitionRegistryPostProcessor disableScheduledMethods() {
        return (BeanDefinitionRegistry registry) -> {
            String processor = TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME;
            if (registry.containsBeanDefinition(processor)) registry.removeBeanDefinition(processor);
        };
    }
}
