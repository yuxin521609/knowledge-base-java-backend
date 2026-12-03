package com.knowledgebase.backend;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = { "app.migrations.enabled=false", "spring.datasource.url=jdbc:h2:mem:testdb" })
class KnowledgeBaseApplicationTests {

    @Test
    void contextLoads() {
    }
}
