package io.github.chenyouxin8.chenaiagent.config;

import jakarta.annotation.Resource;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web MVC 全局配置
 *
 * 注册 SecurityInterceptor 鉴权拦截器。
 *
 * <p>注意路径写法：应用本身设置了 {@code server.servlet.context-path=/api}，
 * 拦截器拿到的是**去掉 context-path 之后**的路径。早期这里写 {@code /api/**}，
 * 结果一条请求都匹配不上——鉴权形同虚设（配置了 Key 也不会校验）。因此必须用 {@code /**}。
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    @Resource
    private SecurityInterceptor securityInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(securityInterceptor)
                .addPathPatterns("/**");
    }
}