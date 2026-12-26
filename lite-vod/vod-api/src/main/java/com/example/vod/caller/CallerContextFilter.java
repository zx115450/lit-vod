package com.example.vod.caller;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 公开 {@code /vod/**} 记为 debug 调用方；请求结束清理 ThreadLocal。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class CallerContextFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            String path = request.getRequestURI();
            if (path != null && path.startsWith("/vod/")) {
                CallerContext.set(new CallerContext.Caller(CallerContext.APP_DEBUG, false));
            }
            filterChain.doFilter(request, response);
        } finally {
            CallerContext.clear();
        }
    }
}
