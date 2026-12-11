
package com.epam.gymcrm.config;

import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.dao.UserDAO;
import com.epam.gymcrm.exception.AuthenticationException;
import com.epam.gymcrm.exception.ForbiddenException;
import com.epam.gymcrm.model.User;
import com.epam.gymcrm.security.ApiAccessService;
import com.epam.gymcrm.security.JwtTokenService;
import com.epam.gymcrm.security.JwtUserStateValidator;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.authentication.builders.AuthenticationManagerBuilder;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.web.context.support.StaticWebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SecurityBoundaryTest {

    private static final String TRAINER_USERNAME = "ana.rojas";
    private static final String REPORT = "/api/v1/reports/trainers/ana.rojas/workload";
    private static final String ORIGIN = "https://gym.example";
    private final SecurityConfig configuration = new SecurityConfig();

    @Test
    void issuesAnaJwtWithOpaqueSubjectAndRejectsExpiredOrRevokedState() {
        var properties = securityProperties(Base64.getEncoder().encodeToString(new byte[32]));
        var key = configuration.jwtSecretKey(properties);
        Clock clock = Clock.fixed(Instant.parse("2026-10-15T10:00:00Z"), ZoneOffset.UTC);
        var issuer = new JwtTokenService(configuration.jwtEncoder(key), properties, clock);
        var user = mock(User.class);
        when(user.getId()).thenReturn(19L);
        when(user.isActive()).thenReturn(true);
        when(user.getUsername()).thenReturn(TRAINER_USERNAME);
        when(user.getRole()).thenReturn(com.epam.gymcrm.model.UserRole.TRAINER);
        when(user.getSecurityVersion()).thenReturn(3L);

        var issued = issuer.issue(user);
        var jwt = configuration.jwtDecoder(key, properties, clock).decode(issued.value());
        assertThat(issued.expiresInSeconds()).isEqualTo(300);
        assertThat(jwt.getIssuedAt()).isEqualTo(clock.instant());
        assertThat(jwt.getExpiresAt()).isEqualTo(clock.instant().plus(Duration.ofMinutes(5)));
        assertThat(jwt.getSubject()).isEqualTo("19");
        assertThat(jwt.getAudience()).containsExactly("gym-api");
        assertThat(jwt.getClaims()).doesNotContainValue(TRAINER_USERNAME);
        Clock expired = Clock.offset(clock, Duration.ofMinutes(7));
        assertThatThrownBy(() -> configuration.jwtDecoder(key, properties, expired).decode(issued.value()))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("expired");

        var users = mock(UserDAO.class);
        when(users.findById(19L)).thenReturn(Optional.of(user));
        var validator = new JwtUserStateValidator(users);
        var authentication = configuration.jwtAuthenticationConverter(validator).convert(jwt);
        var access = new ApiAccessService();
        access.requireActive(authentication);
        access.requireActiveSelf(authentication, TRAINER_USERNAME);
        assertThat(access.requireActiveUserId(authentication)).isEqualTo(19L);
        assertThatThrownBy(() -> access.requireSelf(authentication, "luz.castro")).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> access.requireActiveUserId(null)).isInstanceOf(AuthenticationException.class);
        assertThatThrownBy(() -> access.requireActive(null)).isInstanceOf(AuthenticationException.class);
        assertThatThrownBy(() -> access.requireActive(new UsernamePasswordAuthenticationToken(TRAINER_USERNAME, "placeholder")))
                .isInstanceOf(AuthenticationException.class);

        when(user.getSecurityVersion()).thenReturn(4L);
        assertThatThrownBy(() -> validator.resolvePrincipal(jwt)).isInstanceOf(InvalidBearerTokenException.class);
        assertThatThrownBy(() -> validator.resolvePrincipal(token("ana.rojas", "user_id", 3)))
                .isInstanceOf(InvalidBearerTokenException.class);
        assertThatThrownBy(() -> validator.resolvePrincipal(token("019", "user_id", 3)))
                .isInstanceOf(InvalidBearerTokenException.class);
        assertThatThrownBy(() -> validator.resolvePrincipal(token("19", "legacy", "3")))
                .isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    void validatesSigningKeyBeforeServingRequests() {
        assertThatThrownBy(() -> configuration.jwtSecretKey(securityProperties("%%%")))
                .hasMessage("GYM_JWT_SECRET must be valid Base64");
        assertThatThrownBy(() -> configuration.jwtSecretKey(securityProperties("YQ==")))
                .hasMessage("GYM_JWT_SECRET must contain at least 256 bits");
    }

    @Test
    void protectsAnaReportAndPreservesHtmlFreeAuthenticationProblems() throws Exception {
        var userState = mock(JwtUserStateValidator.class);
        var decoder = mock(JwtDecoder.class);
        when(decoder.decode("expired.fixture.jwt")).thenThrow(new BadJwtException("expired"));
        var servletContext = new MockServletContext();
        try (var context = new StaticWebApplicationContext()) {
            context.setServletContext(servletContext);
            context.getBeanFactory().registerSingleton("jwtDecoder", decoder);
            context.refresh();
            var postProcessor = new ObjectPostProcessor<Object>() {
                @Override
                public <T extends Object> T postProcess(T component) {
                    return component;
                }
            };
            Map<Class<?>, Object> shared = new HashMap<>();
            shared.put(ApplicationContext.class, context);
            var http = new HttpSecurity(postProcessor, new AuthenticationManagerBuilder(postProcessor), shared);
            var cors = configuration.corsConfigurationSource(securityProperties("placeholder"));
            var mapper = JsonMapper.shared();
            var chain = new FilterChainProxy((DefaultSecurityFilterChain) configuration.securityFilterChain(http,
                    mapper, configuration.jwtAuthenticationConverter(userState), cors));

            var missing = new MockHttpServletRequest(servletContext, "GET", REPORT);
            var response = new MockHttpServletResponse();
            new TransactionLoggingFilter().doFilter(missing, response,
                    (request, outgoing) -> chain.doFilter(request, outgoing, new MockFilterChain()));
            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getHeader(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("Bearer");
            assertThat(response.getContentAsString()).contains("/problems/authentication-required");

            var invalid = new MockHttpServletRequest(servletContext, "GET", REPORT);
            invalid.addHeader(HttpHeaders.AUTHORIZATION, "Bearer expired.fixture.jwt");
            var rejected = new MockHttpServletResponse();
            chain.doFilter(invalid, rejected, new MockFilterChain());
            assertThat(rejected.getStatus()).isEqualTo(401);
            assertThat(rejected.getHeader(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("Bearer error=\"invalid_token\"");
            assertThat(rejected.getContentAsString()).contains("/problems/invalid-access-token")
                    .doesNotContain("expired.fixture.jwt");
        }
    }

    private static GymSecurityProperties securityProperties(String secret) {
        return new GymSecurityProperties(new GymSecurityProperties.Jwt("gym-crm", "gym-api",
                Duration.ofMinutes(5), secret), new GymSecurityProperties.Cors(List.of(ORIGIN)));
    }

    private static Jwt token(String subject, String subjectType, Object version) {
        return Jwt.withTokenValue("opaque").header("alg", "HS256").subject(subject)
                .claim("sub_type", subjectType).claim("ver", version).build();
    }
}
