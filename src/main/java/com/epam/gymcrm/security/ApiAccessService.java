package com.epam.gymcrm.security;

import com.epam.gymcrm.exception.AuthenticationException;
import com.epam.gymcrm.exception.ForbiddenException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component
public class ApiAccessService {

    public void requireActive(Authentication authentication) {
        authenticatedUsername(authentication);
    }

    public long requireActiveUserId(Authentication authentication) {
        if (authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof AuthenticatedUser user) {
            return user.id();
        }
        throw new AuthenticationException("Authentication is required");
    }

    public void requireActiveSelf(Authentication authentication, String username) {
        requireSelf(authentication, username);
    }

    public void requireSelf(Authentication authentication, String username) {
        String authenticatedUsername = authenticatedUsername(authentication);
        if (!authenticatedUsername.equals(username)) {
            throw new ForbiddenException("A user can only operate on their own account");
        }
    }

    private String authenticatedUsername(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || authentication.getName() == null || authentication.getName().isBlank()) {
            throw new AuthenticationException("Authentication is required");
        }
        return authentication.getName();
    }
}
