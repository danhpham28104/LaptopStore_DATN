package com.laptopstore.laptopstore.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * DTO chứa response từ FastAPI RAG service trả về cho frontend.
 * Các field camelCase khớp với JSON FastAPI phản hồi.
 */
@Data
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class ChatResponseDto {

    /** Câu trả lời của AI */
    private String answer;

    /**
     * Điểm tin cậy của câu trả lời (0.0 – 1.0).
     * 0.0 khi xảy ra lỗi fallback.
     */
    private Double confidenceScore;

    /** Danh sách nguồn tham chiếu (tên sản phẩm, tài liệu, v.v.) */
    private List<String> citations;

    /** Thông tin còn thiếu hoặc thông báo lỗi thân thiện */
    private List<String> missingInformation;

    /** Danh sách sản phẩm được AI gợi ý */
    private List<RecommendedProductDto> recommendedProducts;

    /** [DEMO-3] recommendation | comparison | fallback | out_of_scope */
    private String mode;

    /** [DEMO-3B] Bảng so sánh có cấu trúc (khi mode = comparison) */
    private List<RecommendedProductDto> comparisonProducts = new ArrayList<>();

    /** [DEMO-3D] true khi dịch vụ AI không phản hồi được và đây là câu trả lời dự phòng */
    private boolean fallback;

    /** [DEMO-3E] true khi FastAPI thực sự gọi LLM thật (Gemini) thành công */
    private Boolean llmUsed;

    /** [DEMO-3D] Thời gian xử lý phía Spring Boot (ms) */
    private Long elapsedMs;

    public ChatResponseDto(String answer, Double confidenceScore, List<String> citations,
                           List<String> missingInformation, List<RecommendedProductDto> recommendedProducts) {
        this.answer = answer;
        this.confidenceScore = confidenceScore;
        this.citations = citations;
        this.missingInformation = missingInformation;
        this.recommendedProducts = recommendedProducts;
    }
}
