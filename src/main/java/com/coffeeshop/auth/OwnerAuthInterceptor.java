package com.coffeeshop.auth;

import com.coffeeshop.api.error.ApiError;
import com.coffeeshop.config.CoffeeShopProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class OwnerAuthInterceptor implements HandlerInterceptor {

    private static final String REALM = "coffee-shop-owner";

    private final CoffeeShopProperties properties;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;

    public OwnerAuthInterceptor(CoffeeShopProperties properties,
                                PasswordEncoder passwordEncoder,
                                ObjectMapper objectMapper) {
        this.properties = properties;
        this.passwordEncoder = passwordEncoder;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String header = request.getHeader("Authorization");
        if (header != null && header.regionMatches(true, 0, "Basic ", 0, 6)) {
            String decoded;
            try {
                decoded = new String(Base64.getDecoder().decode(header.substring(6).trim()),
                        StandardCharsets.UTF_8);
            } catch (IllegalArgumentException malformed) {
                return unauthorized(response);
            }
            int separator = decoded.indexOf(':');
            if (separator >= 0) {
                String username = decoded.substring(0, separator);
                String password = decoded.substring(separator + 1);
                boolean usernameMatches = MessageDigest.isEqual(
                        username.getBytes(StandardCharsets.UTF_8),
                        properties.getOwner().getUsername().getBytes(StandardCharsets.UTF_8));
                boolean passwordMatches = passwordEncoder.matches(
                        password, properties.getOwner().getPasswordHash());
                if (usernameMatches && passwordMatches) {
                    return true;
                }
            }
        }
        // Credentials are never logged.
        return unauthorized(response);
    }

    private boolean unauthorized(HttpServletResponse response) throws Exception {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "Basic realm=\"" + REALM + "\"");
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(),
                new ApiError("UNAUTHORIZED", "Owner authentication required."));
        return false;
    }
}
