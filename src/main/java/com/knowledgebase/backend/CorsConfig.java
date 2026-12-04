package com.knowledgebase.backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * ???????????? Vite ??????????????
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {
    @Value("${FRONTEND_ORIGIN:http://localhost:3333}")
    private String origins;

    /**
     * ?? /api/** ???????????? GET?HEAD ? POST?
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**").allowedOrigins(origins.split(",")).allowedMethods("GET", "HEAD", "POST");
    }
}
