package com.afs.config;

import com.afs.controller.filter.AuthInterceptor;
import com.afs.service.LocalMediaStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

@Configuration
public class AfsConfig implements WebMvcConfigurer {
    @Configuration(proxyBeanMethods = false)
    @Profile("!local-cms")
    @EnableScheduling
    static class SchedulingConfiguration {}

    @Autowired
    private AuthInterceptor authInterceptor;

    @Autowired
    private Environment environment;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Swagger / OpenAPI 文档与接口统计不走签名校验，否则浏览器无法打开 /swagger-ui.html。
        registry.addInterceptor(authInterceptor)
                .excludePathPatterns("/api/**", "/v3/api-docs/**", "/v3/api-docs",
                        "/swagger-ui/**", "/swagger-ui.html", "/webjars/**", "/openapi/**")
                .order(1);
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        if (environment.acceptsProfiles(Profiles.of("local-cms"))) {
            String location = LocalMediaStore.directory().toUri().toString();
            registry.addResourceHandler("/media/**").addResourceLocations(location.endsWith("/") ? location : location + "/");
        }
    }
}
