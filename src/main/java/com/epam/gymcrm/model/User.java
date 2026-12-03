package com.epam.gymcrm.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "users")
public class User {

    private static final Logger log = LoggerFactory.getLogger(User.class);

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "first_name", nullable = false)
    private String firstName;

    @Column(name = "last_name", nullable = false)
    private String lastName;

    @Column(nullable = false, unique = true)
    private String username;

    @Column(nullable = false, length = 255)
    private String password;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private UserRole role;

    @Column(name = "is_active", nullable = false)
    private boolean active;

    @Column(name = "failed_login_attempts", nullable = false, columnDefinition = "integer default 0")
    private int failedLoginAttempts;

    @Column(name = "blocked_until")
    private Instant blockedUntil;

    @Column(name = "security_version", nullable = false, columnDefinition = "bigint default 0")
    private long securityVersion;

    protected User() {
        // Required by Hibernate.
    }

    private User(Builder builder) {
        this.id = builder.id;
        this.firstName = requireText(builder.firstName, "firstName");
        this.lastName = requireText(builder.lastName, "lastName");
        this.username = requireText(builder.username, "username");
        this.password = requirePassword(builder.password);
        this.role = builder.role;
        this.active = builder.active;
        this.failedLoginAttempts = builder.failedLoginAttempts;
        this.blockedUntil = builder.blockedUntil;
        this.securityVersion = builder.securityVersion;
    }

    public Long getId() {
        return id;
    }

    public String getFirstName() {
        return firstName;
    }

    public String getLastName() {
        return lastName;
    }

    public String getUsername() {
        return username;
    }

    public String getPasswordHash() {
        return password;
    }

    public UserRole getRole() {
        return role;
    }

    public boolean isActive() {
        return active;
    }

    public int getFailedLoginAttempts() {
        return failedLoginAttempts;
    }

    public Instant getBlockedUntil() {
        return blockedUntil;
    }

    public long getSecurityVersion() {
        return securityVersion;
    }

    public void updatePersonalData(String firstName, String lastName) {
        this.firstName = requireText(firstName, "firstName");
        this.lastName = requireText(lastName, "lastName");
    }

    public void changePassword(String newPassword) {
        this.password = requirePassword(newPassword);
        incrementSecurityVersion();
    }

    public void setActive(boolean active) {
        if (this.active && !active) {
            incrementSecurityVersion();
        }
        this.active = active;
    }

    public boolean isLoginBlocked(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        return blockedUntil != null && now.isBefore(blockedUntil);
    }

    public boolean registerFailedLogin(
            Instant now,
            int maximumAttempts,
            Duration lockDuration) {
        Objects.requireNonNull(now, "now must not be null");
        Objects.requireNonNull(lockDuration, "lockDuration must not be null");
        if (maximumAttempts < 1 || lockDuration.isNegative() || lockDuration.isZero()) {
            throw new IllegalArgumentException("Invalid brute force protection configuration");
        }
        resetExpiredLoginBlock(now);
        failedLoginAttempts++;
        if (failedLoginAttempts >= maximumAttempts) {
            failedLoginAttempts = maximumAttempts;
            blockedUntil = now.plus(lockDuration);
            return true;
        }
        return false;
    }

    public void recordSuccessfulLogin() {
        failedLoginAttempts = 0;
        blockedUntil = null;
    }

    public void resetExpiredLoginBlock(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        if (blockedUntil != null && !now.isBefore(blockedUntil)) {
            recordSuccessfulLogin();
        }
    }

    public void incrementSecurityVersion() {
        securityVersion++;
    }

    void assignRole(UserRole role) {
        Objects.requireNonNull(role, "role must not be null");
        if (this.role != null && this.role != role) {
            throw new IllegalStateException("A user cannot have more than one role");
        }
        this.role = role;
    }

    public void activate() {
        if (active) {
            log.warn("Invalid state transition for username {}: user is already active", username);
            throw new IllegalStateException("user is already active");
        }
        this.active = true;
    }

    public void deactivate() {
        if (!active) {
            log.warn("Invalid state transition for username {}: user is already inactive", username);
            throw new IllegalStateException("user is already inactive");
        }
        this.active = false;
        incrementSecurityVersion();
    }

    private static String requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value;
    }

    private static String requirePassword(String password) {
        String value = requireText(password, "password");
        return value;
    }

    public static class Builder {
        private Long id;
        private String firstName;
        private String lastName;
        private String username;
        private String password;
        private UserRole role;
        private boolean active;
        private int failedLoginAttempts;
        private Instant blockedUntil;
        private long securityVersion;

        public Builder setId(Long id) {
            this.id = id;
            return this;
        }

        public Builder setFirstName(String firstName) {
            this.firstName = firstName;
            return this;
        }

        public Builder setLastName(String lastName) {
            this.lastName = lastName;
            return this;
        }

        public Builder setUsername(String username) {
            this.username = username;
            return this;
        }

        public Builder setPassword(String password) {
            this.password = password;
            return this;
        }

        public Builder setRole(UserRole role) {
            this.role = role;
            return this;
        }

        public Builder setActive(boolean active) {
            this.active = active;
            return this;
        }

        public Builder setFailedLoginAttempts(int failedLoginAttempts) {
            this.failedLoginAttempts = failedLoginAttempts;
            return this;
        }

        public Builder setBlockedUntil(Instant blockedUntil) {
            this.blockedUntil = blockedUntil;
            return this;
        }

        public Builder setSecurityVersion(long securityVersion) {
            this.securityVersion = securityVersion;
            return this;
        }

        public User build() {
            return new User(this);
        }
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof User user)) {
            return false;
        }
        return id != null && id.equals(user.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }

    @Override
    public String toString() {
        return "User{" +
                "id=" + id +
                ", firstName='" + firstName + '\'' +
                ", lastName='" + lastName + '\'' +
                ", username='" + username + '\'' +
                ", role=" + role +
                ", active=" + active +
                ", failedLoginAttempts=" + failedLoginAttempts +
                ", blockedUntil=" + blockedUntil +
                ", securityVersion=" + securityVersion +
                '}';
    }
}
