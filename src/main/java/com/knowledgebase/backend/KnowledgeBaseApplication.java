package com.knowledgebase.backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Spring Boot 应用入口，负责初始化知识库后端组件。
 */
@SpringBootApplication
public class KnowledgeBaseApplication {

    /**
     * 启动内嵌 Web 服务和 Spring 应用上下文。
     */
    public static void main(String[] args) {
        SpringApplication.run(KnowledgeBaseApplication.class, args);
    }
}
