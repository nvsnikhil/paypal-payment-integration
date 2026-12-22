package dev.nikhil.payments.processing.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/** Protects merchant operations, including read access, independently of provider credentials. */
@Component
public final class MerchantApiInterceptor implements HandlerInterceptor {
    private final byte[] expectedKey;

    public MerchantApiInterceptor(@Value("${merchant.api-key:${PAYMENT_MERCHANT_API_KEY:}}") String key) {
        expectedKey = key != null && key.matches("[A-Za-z0-9_-]{32,128}")
                ? key.getBytes(StandardCharsets.US_ASCII) : null;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        // Match the resolved controller, not a raw URL prefix that could be encoded differently.
        if (!(handler instanceof HandlerMethod method)
                || !PaymentController.class.isAssignableFrom(method.getBeanType())) {
            return true;
        }
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        if (expectedKey == null) {
            return reject(response, 503, "MERCHANT_API_UNCONFIGURED");
        }
        var values = Collections.list(request.getHeaders("X-Merchant-Api-Key"));
        if (values.size() != 1 || !values.get(0).matches("[A-Za-z0-9_-]{32,128}")
                || !MessageDigest.isEqual(expectedKey, values.get(0).getBytes(StandardCharsets.US_ASCII))) {
            return reject(response, 401, "UNAUTHORIZED");
        }
        return true;
    }

    private boolean reject(HttpServletResponse response, int status, String code) throws Exception {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"" + code + "\"}");
        return false;
    }
}
