package com.swu.atch.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration(proxyBeanMethods = false)
public class WebCorsConfig {

    @Bean
    public UrlBasedCorsConfigurationSource corsConfigurationSource(
            @Value("${app.cors.allowed-origins:https://atch-fe.vercel.app}") String origins) {
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(Arrays.stream(origins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isBlank())
                .toList());
        cors.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        // 현재 API는 쿠키 대신 Authorization의 Bearer 토큰을 사용
        cors.setAllowCredentials(false);
        cors.setMaxAge(600L);

        var source = new UrlBasedCorsConfigurationSource();
        // Caddy가 HTTPS를 종료해 앱에서 HTTP로 보일 때도 리플렛 출처만 허용한다.
        var guestbook = new CorsConfiguration();
        guestbook.setAllowedOrigins(List.of("https://leaflet.atch.cloud"));
        guestbook.setAllowedMethods(List.of("GET", "POST"));
        guestbook.setAllowedHeaders(List.of("Content-Type", "X-Request-Id", "X-Guestbook-Browser"));
        guestbook.setExposedHeaders(List.of("Retry-After"));
        source.registerCorsConfiguration("/api/v1/guestbook/**", guestbook);
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }
}
