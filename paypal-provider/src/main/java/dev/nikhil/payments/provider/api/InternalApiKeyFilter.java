package dev.nikhil.payments.provider.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Enumeration;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Fail-closed authentication for a localhost sandbox service.
 * The same randomly generated key is configured on the trusted caller.
 * Do not expose this demo authentication scheme to the public internet.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class InternalApiKeyFilter extends OncePerRequestFilter {
    public static final String HEADER = "X-Internal-Api-Key";
    private final byte[] expectedKey;

    public InternalApiKeyFilter(@Value("${internal.api-key:${PAYMENT_INTERNAL_API_KEY:}}") String key) {
        this.expectedKey = key != null && key.matches("[A-Za-z0-9_-]{32,128}")
                ? key.getBytes(StandardCharsets.UTF_8) : null;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return "/actuator/health".equals(path)
                && ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store");
        if (expectedKey == null) {
            deny(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "INTERNAL_AUTH_UNAVAILABLE", "Internal authentication is not configured.");
            return;
        }
        Enumeration<String> headers = request.getHeaders(HEADER);
        String presentedKey = headers != null && headers.hasMoreElements() ? headers.nextElement() : null;
        if (presentedKey == null || headers.hasMoreElements()
                || !presentedKey.matches("[A-Za-z0-9_-]{32,128}")
                || !MessageDigest.isEqual(expectedKey, presentedKey.getBytes(StandardCharsets.UTF_8))) {
            deny(response, HttpServletResponse.SC_UNAUTHORIZED,
                    "UNAUTHORIZED_INTERNAL_CALL", "Internal authentication is required.");
            return;
        }
        chain.doFilter(request, response);
    }

    private static void deny(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        // Fixed constants only, not request values.
        response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message
                + "\",\"upstreamStatus\":null,\"reconciliationRequired\":false}");
    }
}
