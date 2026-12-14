package com.laptopstore.laptopstore.support;

import com.laptopstore.laptopstore.Service.OtpService;
import com.laptopstore.laptopstore.Service.PaymentService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

/** [DEMO-5C-0] Đổi cấu hình thanh toán/OTP trong test. Tra bean theo tên để các test này biên dịch và chạy được trên 7a67460 (bằng chứng trước khi sửa). */
public abstract class Demo5CSupport extends Demo5ASupport {

    /** Khóa và tài khoản bịa, chỉ dùng trong test. */
    protected static final String STRONG = "k7Qz-91xVb_4hTnLw8RfYc2P", ACCOUNT = "0000111122", BANK = "BANKX";

    @Autowired protected ApplicationContext ctx;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected PaymentService paymentService;
    @Autowired protected OtpService otpService;

    protected void set(Object bean, String field, Object value) {
        ReflectionTestUtils.setField(AopTestUtils.<Object>getUltimateTargetObject(bean), field, value);
    }

    private void set(String bean, String field, Object value) {
        if (ctx.containsBean(bean)) set(ctx.getBean(bean), field, value);
    }

    protected void webhook(String mode, String secret) {
        set(paymentService, "webhookSecret", secret);
        set(paymentService, "webhookMode", mode);
        set("sepayWebhookAuthenticator", "mode", mode);
        set("sepayWebhookAuthenticator", "secret", secret);
        set("demoEnvironment", "webhookMode", mode);
        set("localOtpGate", "webhookMode", mode);
    }

    protected void isolated(boolean on) { set("demoEnvironment", "isolated", on); }
    protected void verified(boolean on) { set("onlinePaymentGate", "realPaymentVerified", on); }
    protected void demoPayment(boolean on) { set(paymentService, "demoPaymentEnabled", on); }
    protected void demoOtp(boolean on) { set(otpService, "demoOtpEnabled", on); }
    protected void localOtp(boolean on, String serverAddress) {
        set("localOtpGate", "localOtpEnabled", on);
        set("localOtpGate", "serverAddress", serverAddress);
    }

    protected void account(String account, String bank) {
        set(paymentService, "vaAccount", account);
        set(paymentService, "bankCode", bank);
    }

    /** Đủ mọi điều kiện nhận tiền thật (giả lập trong test). */
    protected void realPayment() {
        webhook("sepay", STRONG);
        account(ACCOUNT, BANK);
        verified(true);
        isolated(false);
        demoPayment(false);
    }

    /** Như src/test/resources/application.properties. */
    @BeforeEach
    @AfterEach
    void defaults() {
        webhook("demo", "test-webhook-secret");
        account("TEST_VA", "TEST_BANK");
        isolated(true);
        verified(false);
        demoPayment(false);
        demoOtp(false);
        localOtp(false, "");
    }
}
