package com.coffeeshop.config;

import com.coffeeshop.auth.OwnerAuthInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final OwnerAuthInterceptor ownerAuthInterceptor;

    public WebConfig(OwnerAuthInterceptor ownerAuthInterceptor) {
        this.ownerAuthInterceptor = ownerAuthInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(ownerAuthInterceptor).addPathPatterns("/api/v1/owner/**");
    }
}
