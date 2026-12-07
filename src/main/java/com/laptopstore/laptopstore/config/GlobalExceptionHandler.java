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

    /** [DEMO-5A hardening, R8] Tranh chấp dữ liệu (hết giờ chờ khóa, deadlock): tình huống bình thường khi đông khách → 503, không phải 500. */
    @ExceptionHandler(org.springframework.dao.ConcurrencyFailureException.class)
    public Object handleBusy(org.springframework.dao.ConcurrencyFailureException ex, HttpServletRequest request) {
        log.warn("[Busy] URI={} | {}", request != null ? request.getRequestURI() : "N/A", ex.getMessage());
        String msg = com.laptopstore.laptopstore.Service.UserMessages.BUSY;
        if (isApiRequest(request)) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("success", false, "status", 503, "message", msg));
        }
        ModelAndView mav = new ModelAndView("error");
        mav.setStatus(HttpStatus.SERVICE_UNAVAILABLE);
        mav.addObject("statusCode", 503);
        mav.addObject("message", msg);
        return mav;
    }

    @ExceptionHandler(Exception.class)
    public Object handleGenericException(Exception ex, HttpServletRequest request) {
        // [DEMO-4E-A] Lỗi framework đã mang sẵn mã 4xx (415 sai Content-Type, 405 sai method, 400 thiếu tham số...)
        // phải trả đúng mã đó thay vì bị gom thành 500.
        if (ex instanceof org.springframework.web.ErrorResponse er && er.getStatusCode().is4xxClientError()) {
            return handleFrameworkClientError(ex, er, request);
        }
        // [DEMO-4E post-review 2] Dữ liệu request sai dạng nhưng exception không mang mã HTTP (không phải ErrorResponse):
        // tham số/đường dẫn sai kiểu (/orders/abc) và body JSON hỏng -> 400. Lỗi khác vẫn là 500.
        if (isMalformedRequestInput(ex)) {
            return handleMalformedRequestInput(ex, request);
        }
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

    private Object handleFrameworkClientError(Exception ex, org.springframework.web.ErrorResponse er, HttpServletRequest request) {
        int status = er.getStatusCode().value();
        log.warn("[ClientError] {} URI={} | {}", status, request != null ? request.getRequestURI() : "N/A", ex.getMessage());
        String msg = switch (status) {
            case 405 -> "Phương thức yêu cầu không được hỗ trợ cho đường dẫn này.";
            case 406 -> "Định dạng phản hồi yêu cầu không được hỗ trợ.";
            case 415 -> "Định dạng dữ liệu gửi lên không được hỗ trợ. Hãy gửi JSON (Content-Type: application/json).";
            default -> "Yêu cầu không hợp lệ.";
        };
        if (isApiRequest(request) || isJsonEndpoint(request)) {
            return ResponseEntity.status(status).headers(er.getHeaders())
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .body(Map.of("success", false, "status", status, "message", msg));
        }
        ModelAndView mav = new ModelAndView("error");
        mav.setStatus(HttpStatus.valueOf(status));
        mav.addObject("statusCode", status);
        mav.addObject("message", msg);
        return mav;
    }

    /**
     * Chỉ coi là lỗi phía client khi chắc chắn do dữ liệu của REQUEST:
     * <ul>
     *   <li>{@code MethodArgumentTypeMismatchException}: tham số/đường dẫn của handler không chuyển được kiểu
     *       (không dùng {@code TypeMismatchException} chung vì mã nội bộ cũng có thể ném loại đó).</li>
     *   <li>{@code HttpMessageNotReadableException} khi đọc body request; nếu lỗi phát sinh lúc đọc PHẢN HỒI từ dịch vụ
     *       khác ({@code ClientHttpResponse}) hoặc không rõ nguồn thì vẫn là lỗi máy chủ.</li>
     * </ul>
     */
    private boolean isMalformedRequestInput(Exception ex) {
        if (ex instanceof org.springframework.web.method.annotation.MethodArgumentTypeMismatchException) {
            return true;
        }
        if (ex instanceof org.springframework.http.converter.HttpMessageNotReadableException nr) {
            org.springframework.http.HttpInputMessage input = nr.getHttpInputMessage();
            return input != null && !(input instanceof org.springframework.http.client.ClientHttpResponse);
        }
        return false;
    }

    private Object handleMalformedRequestInput(Exception ex, HttpServletRequest request) {
        log.warn("[BadRequest] 400 URI={} | {}", request != null ? request.getRequestURI() : "N/A", ex.getClass().getSimpleName());
        String msg;
        if (ex instanceof org.springframework.web.method.annotation.MethodArgumentTypeMismatchException mm) {
            msg = "Tham số '" + mm.getName() + "' không hợp lệ.";
        } else {
            msg = "Dữ liệu gửi lên không đúng định dạng.";
        }
        if (isApiRequest(request) || isJsonEndpoint(request)) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .body(Map.of("success", false, "status", 400, "message", msg));
        }
        ModelAndView mav = new ModelAndView("error");
        mav.setStatus(HttpStatus.BAD_REQUEST);
        mav.addObject("statusCode", 400);
        mav.addObject("message", msg);
        return mav;
    }

    /** Endpoint JSON của Admin không nằm dưới /api (ví dụ /admin/products/{id}/import-price). */
    private boolean isJsonEndpoint(HttpServletRequest request) {
        if (request == null) return false;
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith("/admin/products/") && uri.endsWith("/import-price");
    }
}
