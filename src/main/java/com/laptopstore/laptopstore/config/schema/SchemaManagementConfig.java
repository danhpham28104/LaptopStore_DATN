package com.laptopstore.laptopstore.config.schema;

import com.laptopstore.laptopstore.config.PresentationModeGuard;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.orm.jpa.EntityManagerFactoryDependsOnPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.nio.file.Path;

/**
 * [DEMO-4E-B] Kết nối migration H2 demo và kiểm tra schema vào vòng đời khởi động.
 *
 * <pre>
 * DataSource ─▶ PresentationModeGuard (chặn cấu hình trình bày/mô phỏng sai trước mọi ghi)
 *            ─▶ DemoH2SchemaMigrator (chỉ H2, chỉ khi app.schema.h2-migrations.enabled=true)
 *            ─▶ EntityManagerFactory (Hibernate ddl-auto theo profile)
 *            ─▶ SchemaReadinessGuard (chỉ đọc; trước CommandLineRunner/seeder và trước khi nhận request)
 * </pre>
 */
@Configuration
public class SchemaManagementConfig {

    public static final String PRESENTATION_GUARD_BEAN = "presentationModeGuard";
    public static final String MIGRATOR_BEAN = "demoH2SchemaMigrator";

    @Bean(name = PRESENTATION_GUARD_BEAN, initMethod = "runAtStartup")
    public PresentationModeGuard presentationModeGuard(Environment environment, DataSource dataSource) {
        return new PresentationModeGuard(environment, dataSource);
    }

    @Bean
    public static EntityManagerFactoryDependsOnPostProcessor entityManagerFactoryDependsOnPresentationGuard() {
        return new EntityManagerFactoryDependsOnPostProcessor(PRESENTATION_GUARD_BEAN);
    }

    @Bean(name = MIGRATOR_BEAN, initMethod = "runAtStartup")
    @ConditionalOnProperty(name = "app.schema.h2-migrations.enabled", havingValue = "true")
    public DemoH2SchemaMigrator demoH2SchemaMigrator(
            DataSource dataSource,
            @Value("${app.schema.h2-migrations.backup-dir:./target/demo_test_db/backups}") String backupDir) {
        return new DemoH2SchemaMigrator(dataSource, Path.of(backupDir));
    }

    /** Bảo đảm migration chạy XONG trước khi Hibernate khởi tạo (giống cách Spring Boot nối Flyway). */
    @Bean
    @ConditionalOnProperty(name = "app.schema.h2-migrations.enabled", havingValue = "true")
    public static EntityManagerFactoryDependsOnPostProcessor entityManagerFactoryDependsOnDemoMigrator() {
        return new EntityManagerFactoryDependsOnPostProcessor(MIGRATOR_BEAN);
    }

    @Bean
    public SchemaReadinessGuard schemaReadinessGuard(DataSource dataSource, EntityManagerFactory entityManagerFactory) {
        return new SchemaReadinessGuard(dataSource, entityManagerFactory);
    }

    @Bean
    public SmartInitializingSingleton schemaReadinessGuardAtStartup(
            SchemaReadinessGuard guard,
            @Value("${app.schema.guard.mode:fail}") String mode) {
        return () -> guard.enforce(SchemaReadinessGuard.Mode.parse(mode));
    }
}
