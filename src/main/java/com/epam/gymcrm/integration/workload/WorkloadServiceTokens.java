package com.epam.gymcrm.integration.workload;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.util.List;

@Component
@Profile("task2")
class WorkloadServiceTokens {

    private final NimbusJwtEncoder encoder;
    private final Clock clock;

    WorkloadServiceTokens(@Value("${gym.workload.jwt.private-key-file}") String keyFile, Clock clock)
            throws IOException, GeneralSecurityException {
        this.clock = clock;
        try (var input = Files.newInputStream(Path.of(keyFile))) {
            if (!(RsaKeyConverters.pkcs8().convert(input) instanceof RSAPrivateCrtKey privateKey)) {
                throw new IllegalArgumentException("Workload signing requires an RSA PKCS#8 private key");
            }
            var spec = new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent());
            var publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
            encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(
                    new JWKSet(new RSAKey.Builder(publicKey).privateKey(privateKey).build())));
        }
    }

    String issue(String scope) {
        var now = clock.instant();
        var claims = JwtClaimsSet.builder().issuer("gym-crm").subject("gym-crm")
                .audience(List.of("gym-workload")).issuedAt(now).expiresAt(now.plusSeconds(60))
                .claim("scope", scope).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims))
                .getTokenValue();
    }
}
