package com.knowledgebase.backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 配置浏览器跨域访问；前端通过 Vite 代理访问时使用同源请求。
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {
    @Value("${FRONTEND_ORIGIN:http://localhost:3333}")
    private String origins;

    /**
     * 为知识库接口配置允许的前端来源和 HTTP 方法。
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**").allowedOrigins(origins.split(",")).allowedMethods("GET", "HEAD", "POST");
    }
}
