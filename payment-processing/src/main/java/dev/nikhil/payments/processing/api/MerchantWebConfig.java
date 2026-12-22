package dev.nikhil.payments.processing.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class MerchantWebConfig implements WebMvcConfigurer {
    private final MerchantApiInterceptor authentication;

    public MerchantWebConfig(MerchantApiInterceptor authentication) {
        this.authentication = authentication;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authentication);
    }
}
