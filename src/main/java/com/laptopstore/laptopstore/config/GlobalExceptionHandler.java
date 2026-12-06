package com.laptopstore.laptopstore.config;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

/**
 * Xử lý ngoại lệ tập trung cho cả giao diện MVC và REST API.
 * Tránh hiển thị trang Whitelabel 500 hoặc làm lộ stack trace ra phía client.
 */
@ControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private boolean isApiRequest(HttpServletRequest request) {
        if (request == null) return false;
        String uri = request.getRequestURI();
        String accept = request.getHeader("Accept");
        String xrw = request.getHeader("X-Requested-With");
        return (uri != null && (uri.startsWith("/api/") || uri.startsWith("/admin/api/") || uri.startsWith("/payment/")))
                || (accept != null && accept.contains("application/json"))
                || "XMLHttpRequest".equalsIgnoreCase(xrw);
    }

    @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
    public void rethrowSecurityExceptions(RuntimeException ex) {
        // Nhường cho Spring Security ExceptionTranslationFilter xử lý 401/403 hoặc redirect /login
        throw ex;
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public Object handleNotFound(NoResourceFoundException ex, HttpServletRequest request) {
        if (isApiRequest(request)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("success", false, "status", 404, "message", "Không tìm thấy tài nguyên yêu cầu."));
        }
        ModelAndView mav = new ModelAndView("error");
        mav.setStatus(HttpStatus.NOT_FOUND);
        mav.addObject("statusCode", 404);
        mav.addObject("message", "Trang hoặc tài nguyên bạn tìm kiếm không tồn tại.");
        return mav;
    }

    /** [DEMO-4A] ResponseStatusException (vd: 404 khi khách mở URL sản phẩm đã ẩn) -> đúng mã trạng thái, không thành 500. */
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public Object handleResponseStatus(org.springframework.web.server.ResponseStatusException ex, HttpServletRequest request) {
        int code = ex.getStatusCode().value();
        String msg = (ex.getReason() != null && !ex.getReason().isBlank()) ? ex.getReason() : "Yêu cầu không hợp lệ.";
        if (isApiRequest(request)) {
            return ResponseEntity.status(code).body(Map.of("success", false, "status", code, "message", msg));
        }
        ModelAndView mav = new ModelAndView("error");
        mav.setStatus(HttpStatus.valueOf(code));
        mav.addObject("statusCode", code);
        mav.addObject("message", msg);
        return mav;
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Object handleMaxUploadSize(MaxUploadSizeExceededException ex, HttpServletRequest request) {
        log.warn("[Upload] File tải lên vượt quá dung lượng cho phép: {}", ex.getMessage());
        String msg = "Tệp tải lên vượt quá dung lượng tối đa cho phép. Vui lòng chọn ảnh nhỏ hơn.";
        if (isApiRequest(request)) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                    .body(Map.of("success", false, "status", 413, "message", msg));
        }
        ModelAndView mav = new ModelAndView("error");
        mav.setStatus(HttpStatus.PAYLOAD_TOO_LARGE);
        mav.addObject("statusCode", 413);
        mav.addObject("message", msg);
        return mav;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public Object handleBadRequest(IllegalArgumentException ex, HttpServletRequest request) {
        log.warn("[BadRequest] URI={} | {}", request != null ? request.getRequestURI() : "N/A", ex.getMessage());
        String msg = (ex.getMessage() != null && !ex.getMessage().isBlank())
                ? ex.getMessage()
                : "Dữ liệu gửi lên không hợp lệ.";
        if (isApiRequest(request)) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("success", false, "status", 400, "message", msg));
        }
        ModelAndView mav = new ModelAndView("error");
        mav.setStatus(HttpStatus.BAD_REQUEST);
        mav.addObject("statusCode", 400);
        mav.addObject("message", msg);
        return mav;
    }

    @ExceptionHandler(Exception.class)
    public Object handleGenericException(Exception ex, HttpServletRequest request) {
        log.error("[Error] Unhandled exception at URI={}: {}",
                request != null ? request.getRequestURI() : "N/A", ex.getMessage(), ex);
        String msg = "Đã xảy ra lỗi trong quá trình xử lý yêu cầu. Vui lòng thử lại sau.";
        if (isApiRequest(request)) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("success", false, "status", 500, "message", msg));
        }
        ModelAndView mav = new ModelAndView("error");
        mav.setStatus(HttpStatus.INTERNAL_SERVER_ERROR);
        mav.addObject("statusCode", 500);
        mav.addObject("message", msg);
        return mav;
    }
}
