package io.github.chenyouxin8.chenaiagent.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;
import java.util.List;

/**
 * 全局跨域配置。
 *
 * <p>原实现是 {@code allowedOriginPatterns("*")} + {@code allowCredentials(true)}：
 * 任意站点都能带凭证调用本服务接口，属于典型的 CORS 配置错误。
 * 现在改为白名单，来源由 {@code chenmanus.cors.allowed-origins} 指定，
 * 默认只放行本地前端（127.0.0.1 / localhost 的 5173）。
 *
 * <p>不要把它配成 {@code *}：与 allowCredentials 同时使用会被浏览器拒绝，也失去白名单的意义。
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    private static final String DEFAULT_ORIGINS = "http://127.0.0.1:5173,http://localhost:5173";

    private final List<String> allowedOrigins;

    public CorsConfig(@Value("${chenmanus.cors.allowed-origins:" + DEFAULT_ORIGINS + "}") String origins) {
        this.allowedOrigins = Arrays.stream(origins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isBlank())
                .toList();
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins.isEmpty()) {
            // 显式留空表示不开放任何跨域，不做兜底放行
            return;
        }
        registry.addMapping("/**")
                .allowCredentials(true)
                .allowedOrigins(allowedOrigins.toArray(new String[0]))
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders("*")
                .maxAge(3600);
    }
}
