package com.epam.gymcrm.security;

import com.epam.gymcrm.dao.UserDAO;
import com.epam.gymcrm.model.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class JwtUserStateValidator implements OAuth2TokenValidator<Jwt> {

    private static final Logger log = LoggerFactory.getLogger(JwtUserStateValidator.class);
    private static final OAuth2Error INVALID_TOKEN = new OAuth2Error(
            "invalid_token", "The token is no longer valid", null);

    private final UserDAO userDAO;

    public JwtUserStateValidator(UserDAO userDAO) {
        this.userDAO = userDAO;
    }

    @Override
    @Transactional(readOnly = true)
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        String username = jwt.getSubject();
        Number tokenVersion = jwt.getClaim("ver");
        if (username == null || username.isBlank() || tokenVersion == null) {
            log.warn("SECURITY_TOKEN_REJECTED reason=missing_user_state_claims");
            return OAuth2TokenValidatorResult.failure(INVALID_TOKEN);
        }

        User user = userDAO.findByUsername(username).orElse(null);
        if (user == null || !user.isActive()
                || tokenVersion.longValue() != user.getSecurityVersion()) {
            log.warn("SECURITY_TOKEN_REJECTED username={} reason=inactive_or_revoked", username);
            return OAuth2TokenValidatorResult.failure(INVALID_TOKEN);
        }
        return OAuth2TokenValidatorResult.success();
    }
}
