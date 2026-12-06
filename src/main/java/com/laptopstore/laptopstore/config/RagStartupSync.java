package com.laptopstore.laptopstore.config;

import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Service.RagIntegrationService;
import com.laptopstore.laptopstore.dto.RagSyncReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * [DEMO-3A] Tự đồng bộ toàn phần DB -> ChromaDB khi ứng dụng khởi động (chỉ bật trong profile demo-test).
 * Chạy ở luồng nền, không chặn khởi động; nếu dịch vụ RAG chưa bật thì thử lại vài lần rồi bỏ qua (chỉ ghi log).
 */
@Component
@ConditionalOnProperty(name = "app.rag.sync-on-startup", havingValue = "true")
public class RagStartupSync {

    private static final Logger log = LoggerFactory.getLogger(RagStartupSync.class);

    private final RagIntegrationService ragIntegrationService;
    private final ProductRepository productRepository;
    private final TransactionTemplate tx;
    private final int attempts;
    private final long delayMs;

    public RagStartupSync(RagIntegrationService ragIntegrationService,
                          ProductRepository productRepository,
                          PlatformTransactionManager txManager,
                          @Value("${app.rag.startup-sync-attempts:6}") int attempts,
                          @Value("${app.rag.startup-sync-delay-ms:5000}") long delayMs) {
        this.ragIntegrationService = ragIntegrationService;
        this.productRepository = productRepository;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setReadOnly(true);
        this.attempts = attempts;
        this.delayMs = delayMs;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        Thread t = new Thread(this::runWithRetry, "rag-startup-sync");
        t.setDaemon(true);
        t.start();
    }

    void runWithRetry() {
        for (int i = 1; i <= attempts; i++) {
            RagSyncReport report = tx.execute(s -> ragIntegrationService.reconcileAll(productRepository.findAll()));
            if (report != null && report.isSuccess()) {
                log.info("[RAG-STARTUP] {}", report.toSummary());
                return;
            }
            log.warn("[RAG-STARTUP] Lần {}/{} chưa đồng bộ được: {}", i, attempts,
                    report != null ? report.getMessage() : "null");
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        log.warn("[RAG-STARTUP] Bỏ qua đồng bộ khi khởi động. Admin có thể bấm 'Đồng bộ AI RAG' sau khi bật dịch vụ AI.");
    }
}
