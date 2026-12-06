package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Controller.AdminOrderController;
import com.laptopstore.laptopstore.Service.AdminOrderWorkflowService;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.ReturnRequestService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * [DEMO-4E / mục VII] AdminOrderController phải có đủ dependency; thiếu là lỗi cấu hình lộ ra ngay,
 * không còn null-guard im lặng.
 */
@SpringBootTest
class Demo4EDependencyInjectionTest {

    @Autowired private AdminOrderController controller;

    @Test
    void springContextInjectsAllRequiredDependencies() {
        assertNotNull(ReflectionTestUtils.getField(controller, "orderService"));
        assertNotNull(ReflectionTestUtils.getField(controller, "workflowService"));
        assertNotNull(ReflectionTestUtils.getField(controller, "returnRequestService"));
    }

    @Test
    void missingReturnRequestServiceFailsFastInsteadOfSilentFallback() {
        NullPointerException ex = assertThrows(NullPointerException.class, () -> new AdminOrderController(
                mock(OrderService.class), mock(AdminOrderWorkflowService.class), null));
        assertEquals("returnRequestService", ex.getMessage());
    }
}
