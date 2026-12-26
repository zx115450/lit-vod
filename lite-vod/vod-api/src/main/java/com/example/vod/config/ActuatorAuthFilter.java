package com.example.vod.config;

import com.example.vod.service.InternalTokenValidator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

/**
 * Prometheus 指标不对公网裸奔：{@code /actuator/prometheus} 须带内部 Token。
 * {@code /actuator/health} 保持开放，供探活。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class ActuatorAuthFilter extends OncePerRequestFilter {

    private final InternalTokenValidator tokenValidator;

    public ActuatorAuthFilter(InternalTokenValidator tokenValidator) {
        this.tokenValidator = tokenValidator;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path != null && path.startsWith("/actuator/") && !path.startsWith("/actuator/health")) {
            try {
                tokenValidator.requireValid(request.getHeader(InternalTokenValidator.HEADER));
            } catch (ResponseStatusException ex) {
                response.setStatus(HttpStatus.UNAUTHORIZED.value());
                return;
            }
        }
        filterChain.doFilter(request, response);
    }
}
