package com.tomato.tomato_backend.security;

import com.tomato.tomato_backend.entity.Role;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtFilter extends OncePerRequestFilter {
    private final JwtService jwt;

    public JwtFilter(JwtService jwt) { this.jwt = jwt; }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String p = req.getServletPath();
        return !p.startsWith("/api/") || p.startsWith("/api/auth/")
                || p.equals("/api/eval/actors") || p.equals("/api/payments/webhook");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        try {
            String header = req.getHeader("Authorization");
            if (header == null || !header.startsWith("Bearer ")) throw new IllegalArgumentException();
            var claims = jwt.parse(header.substring(7));
            req.setAttribute("userId", UUID.fromString(claims.getSubject()));
            req.setAttribute("role", Role.valueOf(claims.get("role", String.class)));
        } catch (Exception e) {
            res.setStatus(401);
            res.setContentType("application/json");
            res.getWriter().write("{\"error\":{\"code\":\"UNAUTHORIZED\",\"message\":\"Missing or invalid token\"}}");
            return;
        }
        chain.doFilter(req, res);
    }
}