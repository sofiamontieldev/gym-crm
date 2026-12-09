package com.epam.gymcrm.service;

import com.epam.gymcrm.dao.UserDAO;
import com.epam.gymcrm.exception.AuthenticationException;
import com.epam.gymcrm.exception.InvalidRequestFieldException;
import com.epam.gymcrm.model.User;
import com.epam.gymcrm.monitoring.GymMetrics;
import com.epam.gymcrm.security.JwtToken;
import com.epam.gymcrm.security.JwtTokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Service
public class AuthenticationService {

    private static final Logger log = LoggerFactory.getLogger(AuthenticationService.class);
    private static final String AUTHENTICATION_FAILED =
            "Sign-in failed. Check your username and password and try again.";
    private static final int MAXIMUM_FAILED_LOGINS = 3;
    private static final Duration LOGIN_LOCK_DURATION = Duration.ofMinutes(5);

    private final UserDAO userDAO;
    private final PasswordEncoder passwordEncoder;
    private final GymMetrics gymMetrics;
    private final JwtTokenService jwtTokenService;
    private final Clock clock;

    public AuthenticationService(
            UserDAO userDAO,
            PasswordEncoder passwordEncoder,
            GymMetrics gymMetrics,
            JwtTokenService jwtTokenService,
            Clock clock) {

        this.userDAO = userDAO;
        this.passwordEncoder = passwordEncoder;
        this.gymMetrics = gymMetrics;
        this.jwtTokenService = jwtTokenService;
        this.clock = clock;
    }

    @Transactional(noRollbackFor = AuthenticationException.class)
    public JwtToken login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw rejectedAuthentication(username);
        }

        User user = userDAO.findByUsernameForUpdate(username)
                .orElseThrow(() -> rejectedAuthentication(username));
        Instant now = clock.instant();
        user.resetExpiredLoginBlock(now);
        if (user.isLoginBlocked(now)) {
            log.warn("SECURITY_LOGIN_FAILURE reason=temporarily_locked");
            throw new AuthenticationException(AUTHENTICATION_FAILED);
        }

        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            boolean locked = user.registerFailedLogin(
                    now, MAXIMUM_FAILED_LOGINS, LOGIN_LOCK_DURATION);
            if (locked) {
                log.warn("SECURITY_ACCOUNT_LOCKED subjectId={} durationMinutes={}",
                        user.getId(), LOGIN_LOCK_DURATION.toMinutes());
            } else {
                log.warn("SECURITY_LOGIN_FAILURE subjectId={} attempt={}",
                        user.getId(), user.getFailedLoginAttempts());
            }
            throw new AuthenticationException(AUTHENTICATION_FAILED);
        }

        if (!user.isActive()) {
            log.warn("SECURITY_LOGIN_FAILURE reason=inactive");
            throw new AuthenticationException(AUTHENTICATION_FAILED);
        }

        user.recordSuccessfulLogin();
        JwtToken token = jwtTokenService.issue(user);
        log.info("SECURITY_LOGIN_SUCCESS subjectId={}", user.getId());
        return token;
    }

    @Transactional(readOnly = true)
    public User authenticate(String username, String password) {
        User user = verifyCredentials(username, password);
        if (!user.isActive()) {
            log.warn("SECURITY_AUTHENTICATION_REJECTED reason=inactive");
            throw new AuthenticationException("User is inactive");
        }
        return user;
    }

    @Transactional(readOnly = true)
    public User verifyCredentials(String username, String password) {
        if (username == null || username.isBlank() || password == null) {
            throw rejectedAuthentication(username);
        }

        User user = userDAO.findByUsername(username)
                .orElseThrow(() -> rejectedAuthentication(username));

        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw rejectedAuthentication(username);
        }
        return user;
    }

    @Transactional
    public void changePassword(String username, String currentPassword, String newPassword) {
        User user = verifyCredentials(username, currentPassword);
        if (newPassword == null || newPassword.length() != 10) {
            throw new InvalidRequestFieldException("newPassword", "Size",
                    "The new password must contain exactly 10 characters.");
        }
        user.changePassword(passwordEncoder.encode(newPassword));
        gymMetrics.passwordChanged(user.getRole());
        log.info("SECURITY_PASSWORD_CHANGED");
    }

    @Transactional
    public void logout(Long userId) {
        User user = userDAO.findByIdForUpdate(userId)
                .orElseThrow(() -> new AuthenticationException(AUTHENTICATION_FAILED));
        user.incrementSecurityVersion();
        log.info("SECURITY_LOGOUT subjectId={} scope=all_tokens", user.getId());
    }

    private static AuthenticationException rejectedAuthentication(String username) {
        log.warn("SECURITY_LOGIN_FAILURE reason=invalid_credentials");
        return new AuthenticationException(AUTHENTICATION_FAILED);
    }
}
