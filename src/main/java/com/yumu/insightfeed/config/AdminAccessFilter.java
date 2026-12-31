package com.yumu.insightfeed.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

/** Single-operator, stateless authentication. No cookie or query-string credentials. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AdminAccessFilter extends OncePerRequestFilter {
    private static final Set<String> PUBLIC_STATIC = Set.of(
            "/", "/index.html", "/app.js", "/styles.css", "/favicon.ico",
            "/actuator/health", "/api-docs.html", "/api-docs.js",
            "/swagger-ui/swagger-ui.css", "/swagger-ui/swagger-ui-bundle.js");
    private final byte[] token;

    public AdminAccessFilter(@Value("${insightfeed.admin.token:}") String token) {
        this.token = token == null ? new byte[0] : token.getBytes(StandardCharsets.UTF_8);
        if (this.token.length != 0 && this.token.length < 32) {
            throw new IllegalStateException("INSIGHTFEED_ADMIN_TOKEN must contain at least 32 bytes");
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws IOException, ServletException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        String path = request.getRequestURI().substring(request.getContextPath().length());
        // Fail closed: only exact paths with known read-only handlers are public.
        boolean read = "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod());
        boolean publicRead = read && (PUBLIC_STATIC.contains(path)
                || "/api/articles".equals(path)
                || path.matches("/api/articles/[0-9]+")
                || "/api/digest/daily".equals(path));
        if (publicRead) {
            chain.doFilter(request, response);
            return;
        }
        response.setHeader("Cache-Control", "no-store");
        String authorization = request.getHeader("Authorization");
        boolean valid = token.length >= 32 && authorization != null
                && authorization.startsWith("Bearer ")
                && authorization.length() <= 4096
                && MessageDigest.isEqual(token,
                    authorization.substring(7).getBytes(StandardCharsets.UTF_8));
        if (!valid) {
            response.setStatus(401);
            response.setHeader("WWW-Authenticate", "Bearer");
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"Administrator authentication required\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
