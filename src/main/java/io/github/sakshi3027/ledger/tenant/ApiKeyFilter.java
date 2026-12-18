package io.github.sakshi3027.ledger.tenant;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * every api request needs "Authorization: Bearer <api key>". the key picks
 * the tenant for the rest of the request. /admin needs the admin token
 * instead. health, metrics and the api docs are open.
 */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {

    private final TenantService tenants;
    private final ObjectMapper json;
    private final byte[] adminToken;

    public ApiKeyFilter(TenantService tenants, ObjectMapper json, @Value("${ledger.admin-token:}") String adminToken) {
        this.tenants = tenants;
        this.json = json;
        this.adminToken = adminToken.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        var path = req.getRequestURI();
        return path.startsWith("/actuator") || path.startsWith("/v3/api-docs") || path.startsWith("/swagger-ui")
                || path.equals("/error");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        var auth = req.getHeader("Authorization");
        var token = auth != null && auth.startsWith("Bearer ") ? auth.substring(7).trim() : null;

        if (req.getRequestURI().startsWith("/admin")) {
            // no admin token configured means no admin api at all.
            // MessageDigest.isEqual takes the same time however much matches,
            // so the token can't be guessed a character at a time
            if (token == null || adminToken.length == 0
                    || !MessageDigest.isEqual(adminToken, token.getBytes(StandardCharsets.UTF_8))) {
                unauthorized(res, "admin endpoints need the admin token");
                return;
            }
            chain.doFilter(req, res);
            return;
        }

        var tenant = token == null ? null : tenants.tenantFor(token).orElse(null);
        if (tenant == null) {
            unauthorized(res, "send a valid api key as Authorization: Bearer <key>");
            return;
        }
        Tenant.set(tenant);
        try {
            chain.doFilter(req, res);
        } finally {
            Tenant.clear(); // threads are pooled, never let a tenant leak into the next request
        }
    }

    private void unauthorized(HttpServletResponse res, String detail) throws IOException {
        res.setStatus(HttpStatus.UNAUTHORIZED.value());
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        res.setHeader("WWW-Authenticate", "Bearer");
        json.writeValue(res.getOutputStream(), ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, detail));
    }
}
