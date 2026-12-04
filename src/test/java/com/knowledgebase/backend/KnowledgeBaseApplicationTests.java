package com.knowledgebase.backend;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 最小启动验证：使用内存数据库并关闭 PostgreSQL 迁移，检查 Spring 组件能正常装配。
 * 此测试不覆盖实际数据库、文件上传或业务状态流转。
 */
@SpringBootTest(properties = { "app.migrations.enabled=false", "spring.datasource.url=jdbc:h2:mem:testdb" })
class KnowledgeBaseApplicationTests {

    /** Spring 上下文能完成初始化即表示启动配置基本有效。 */
    @Test
    void contextLoads() {
    }
}
