package com.railsecure.ticketing;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.railsecure.common.ApiException;
import com.railsecure.common.RailSecureProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SigningKeyServiceTest {
    @TempDir
    Path tempDir;

    private SigningKeyService service;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setup() {
        jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any())).thenReturn(1);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class))).thenReturn(List.of());

        RailSecureProperties props = new RailSecureProperties(
                new RailSecureProperties.Demo(true),
                "railsecure-demo.local",
                "railsecure-verifier-demo",
                "Dakshin Rail Demo",
                "DEMO • NOT VALID FOR TRAVEL",
                tempDir.toString(),
                tempDir.resolve("pdfs").toString(),
                "test-key",
                "test-1",
                List.of("http://localhost:5173"),
                480, 120,
                new RailSecureProperties.Sync(50, 524288),
                new RailSecureProperties.Outbox(1500, 5, false),
                new RailSecureProperties.RateLimit(false, 600, 240, 120, 30)
        );
        service = new SigningKeyService(props, jdbc);
        service.init();
    }

    @Test
    void signAndVerifyValidEs256Ticket() throws Exception {
        String claims = "{\"iss\":\"railsecure-demo.local\",\"aud\":\"railsecure-verifier-demo\",\"jti\":\"TKT-1\",\"demo\":\"NOT_VALID_FOR_TRAVEL\"}";
        String compact = service.signClaimsJson(claims);

        // Make public key visible via stubbed DB query
        ECKey pub = ECKey.parse(java.nio.file.Files.readString(tempDir.resolve("es256-active-key.json"))).toPublicJWK();
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class))).thenReturn(
                List.of(new SigningKeyService.SigningKeyMeta(
                        service.getActiveKid(), "ES256", "ACTIVE", Instant.now(), null, pub.toJSONString(), "test"
                ))
        );
        service.refreshPublicKeyCache();

        var verified = service.verifyCompact(compact);
        assertEquals(service.getActiveKid(), verified.kid());
        assertEquals("TKT-1", verified.claims().get("jti"));
    }

    @Test
    void rejectsTamperedSignature() throws Exception {
        String claims = "{\"iss\":\"railsecure-demo.local\",\"aud\":\"railsecure-verifier-demo\",\"jti\":\"TKT-2\"}";
        String compact = service.signClaimsJson(claims);
        ECKey pub = ECKey.parse(java.nio.file.Files.readString(tempDir.resolve("es256-active-key.json"))).toPublicJWK();
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class))).thenReturn(
                List.of(new SigningKeyService.SigningKeyMeta(
                        service.getActiveKid(), "ES256", "ACTIVE", Instant.now(), null, pub.toJSONString(), "test"
                ))
        );
        service.refreshPublicKeyCache();

        String[] parts = compact.split("\\.");
        int pos = Math.min(10, parts[2].length() / 2);
        char orig = parts[2].charAt(pos);
        String tampered = parts[0] + "." + parts[1] + "." + parts[2].substring(0, pos) + (orig == 'A' ? 'B' : 'A') + parts[2].substring(pos + 1);

        assertThrows(SigningKeyService.SignatureInvalidException.class, () -> service.verifyCompact(tampered));
    }

    @Test
    void rejectsDisallowedAlgorithmAndEmbeddedJku() throws Exception {
        // HS256 should be rejected immediately
        JWSObject hs = new JWSObject(
                new JWSHeader.Builder(JWSAlgorithm.HS256)
                        .type(new JOSEObjectType(SigningKeyService.JWS_TYPE))
                        .keyID("rs-demo-es256-2027-01")
                        .build(),
                new Payload("{\"iss\":\"railsecure-demo.local\",\"aud\":\"railsecure-verifier-demo\"}")
        );
        hs.sign(new MACSigner("01234567890123456789012345678901"));
        ApiException ex1 = assertThrows(ApiException.class, () -> service.verifyCompact(hs.serialize()));
        assertEquals("DISALLOWED_ALGORITHM", ex1.getCode());

        // Malformed non-demo text rejected
        ApiException ex2 = assertThrows(ApiException.class, () -> service.verifyCompact("NOT-A-VALID-QR"));
        assertEquals("INVALID_FORMAT", ex2.getCode());

        // Embedded jku URL must be rejected
        ECKey attacker = new ECKeyGenerator(Curve.P_256).keyID("attacker-key").generate();
        JWSObject evil = new JWSObject(
                new JWSHeader.Builder(JWSAlgorithm.ES256)
                        .type(new JOSEObjectType(SigningKeyService.JWS_TYPE))
                        .keyID("attacker-key")
                        .jwkURL(new java.net.URI("https://evil.example/jwks.json"))
                        .build(),
                new Payload("{\"iss\":\"railsecure-demo.local\",\"aud\":\"railsecure-verifier-demo\"}")
        );
        evil.sign(new com.nimbusds.jose.crypto.ECDSASigner(attacker));
        ApiException ex3 = assertThrows(ApiException.class, () -> service.verifyCompact(evil.serialize()));
        assertEquals("UNTRUSTED_KEY_REFERENCE", ex3.getCode());
    }

    @Test
    void rejectsUnknownOrRevokedKey() throws Exception {
        String claims = "{\"iss\":\"railsecure-demo.local\",\"aud\":\"railsecure-verifier-demo\",\"jti\":\"TKT-3\"}";
        String compact = service.signClaimsJson(claims);
        // Empty trusted key list simulates revoked/unknown key
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class))).thenReturn(List.of());
        service.refreshPublicKeyCache();

        assertThrows(SigningKeyService.KeyNotTrustedException.class, () -> service.verifyCompact(compact));
    }

    @Test
    void rejectsWrongIssuerAndWrongAudience() throws Exception {
        ECKey pub = ECKey.parse(java.nio.file.Files.readString(tempDir.resolve("es256-active-key.json"))).toPublicJWK();
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class))).thenReturn(
                List.of(new SigningKeyService.SigningKeyMeta(
                        service.getActiveKid(), "ES256", "ACTIVE", Instant.now(), null, pub.toJSONString(), "test"
                ))
        );
        service.refreshPublicKeyCache();

        String badIss = service.signClaimsJson("{\"iss\":\"other-railway\",\"aud\":\"railsecure-verifier-demo\"}");
        assertEquals("INVALID_ISSUER", assertThrows(ApiException.class, () -> service.verifyCompact(badIss)).getCode());

        String badAud = service.signClaimsJson("{\"iss\":\"railsecure-demo.local\",\"aud\":\"wrong-aud\"}");
        assertEquals("INVALID_AUDIENCE", assertThrows(ApiException.class, () -> service.verifyCompact(badAud)).getCode());
    }
}
