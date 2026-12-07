package com.epam.gymcrm.security;

import com.epam.gymcrm.dao.UserDAO;
import com.epam.gymcrm.model.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class JwtUserStateValidator {

    private static final Logger log = LoggerFactory.getLogger(JwtUserStateValidator.class);
    private final UserDAO userDAO;

    public JwtUserStateValidator(UserDAO userDAO) {
        this.userDAO = userDAO;
    }

    @Transactional(readOnly = true)
    public OAuth2AuthenticatedPrincipal resolvePrincipal(Jwt jwt) {
        Object tokenVersion = jwt.getClaims().get(JwtTokenService.SECURITY_VERSION_CLAIM);
        if (!JwtTokenService.USER_ID_SUBJECT_TYPE.equals(jwt.getClaims().get(JwtTokenService.SUBJECT_TYPE_CLAIM))
                || !(tokenVersion instanceof Integer || tokenVersion instanceof Long)) {
            throw invalidToken("invalid_user_state_claims");
        }

        String subject = jwt.getSubject();
        long userId;
        try {
            userId = Long.parseLong(subject);
        } catch (NumberFormatException exception) {
            throw invalidToken("invalid_user_id");
        }
        if (userId <= 0 || !Long.toString(userId).equals(subject)) {
            throw invalidToken("invalid_user_id");
        }

        User user = userDAO.findById(userId).orElse(null);
        if (user == null || !user.isActive()
                || ((Number) tokenVersion).longValue() != user.getSecurityVersion()) {
            throw invalidToken("unknown_inactive_or_revoked");
        }
        return new AuthenticatedUser(userId, user.getUsername(), jwt.getClaims());
    }

    private static InvalidBearerTokenException invalidToken(String reason) {
        log.warn("SECURITY_TOKEN_REJECTED reason={}", reason);
        return new InvalidBearerTokenException("The token is no longer valid");
    }
}
