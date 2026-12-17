package org.example.nova_order_service.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@Component
public class GatewayServiceAuthFilter extends OncePerRequestFilter {
    private static final List<String> PUBLIC_PREFIXES = List.of();

    private final String expectedToken;

    public GatewayServiceAuthFilter(@Value("${internal.service.token:}") String expectedToken) {
        this.expectedToken = expectedToken == null ? "" : expectedToken;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.equals("/health")
                || path.equals("/ready")
                || path.startsWith("/actuator/health")
                || PUBLIC_PREFIXES.stream().anyMatch(path::startsWith);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (expectedToken.length() < 32) {
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Internal service authentication is not configured");
            return;
        }

        String suppliedToken = request.getHeader("x-internal-service-token");
        if (suppliedToken == null || !MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8),
                suppliedToken.getBytes(StandardCharsets.UTF_8)
        )) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Internal service authentication required");
            return;
        }

        filterChain.doFilter(request, response);
    }
}
