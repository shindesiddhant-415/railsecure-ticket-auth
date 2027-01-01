package com.railsecure.ticketing;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.railsecure.common.ApiException;
import com.railsecure.common.RailSecureProperties;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.text.ParseException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ES256 (P-256) JWS signing and verification service using Nimbus JOSE+JWT.
 * - Private keys are generated locally once, persisted outside version control in keysDir,
 *   and NEVER stored in PostgreSQL or returned by any API endpoint.
 * - Public keys are registered in signing_keys so overlapping keys survive rotation
 *   and offline devices verify using locally trusted keys only.
 * - Uses versioned demo-specific JWS typ header: "railsecure-demo+jws".
 */
@Service
public class SigningKeyService {
    private static final Logger log = LoggerFactory.getLogger(SigningKeyService.class);
    public static final String JWS_TYPE = "railsecure-demo+jws";
    public static final String SCHEMA_VERSION = "2.0-demo";

    public record SigningKeyMeta(
            String kid,
            String algorithm,
            String status,
            Instant validFrom,
            Instant validUntil,
            String publicJwkJson,
            String notes
    ) {}

    public record VerifiedJws(String kid, Map<String, Object> claims, String rawCompact) {}

    private final RailSecureProperties props;
    private final JdbcTemplate jdbc;
    private final Map<String, ECKey> publicKeysByKid = new ConcurrentHashMap<>();
    private volatile ECKey activeSigningKey;

    public SigningKeyService(RailSecureProperties props, JdbcTemplate jdbc) {
        this.props = props;
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void init() {
        try {
            Path dir = Path.of(props.keysDir() == null ? "./data/keys" : props.keysDir());
            Files.createDirectories(dir);
            Path keyFile = dir.resolve("es256-active-key.json");

            if (Files.exists(keyFile)) {
                String json = Files.readString(keyFile);
                activeSigningKey = ECKey.parse(json);
                log.info("Loaded persisted ES256 signing key kid={}", activeSigningKey.getKeyID());
            } else {
                String kid = "rs-demo-es256-2027-01";
                activeSigningKey = new ECKeyGenerator(Curve.P_256)
                        .keyUse(KeyUse.SIGNATURE)
                        .algorithm(JWSAlgorithm.ES256)
                        .keyID(kid)
                        .generate();
                Files.writeString(keyFile, activeSigningKey.toJSONString());
                log.info("Generated new local ES256 signing key kid={} at {}", kid, keyFile.toAbsolutePath());
            }

            // Ensure active public key is recorded in signing_keys (public JWK ONLY!)
            String pubJson = activeSigningKey.toPublicJWK().toJSONString();
            Integer existing = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM signing_keys WHERE kid = ?", Integer.class, activeSigningKey.getKeyID());
            if (existing == null || existing == 0) {
                jdbc.update("""
                        INSERT INTO signing_keys (kid, algorithm, public_jwk_json, status, valid_from, notes)
                        VALUES (?, 'ES256', ?, 'ACTIVE', ?, 'Auto-registered local ES256 public key')
                        """, activeSigningKey.getKeyID(), pubJson, Timestamp.from(Instant.now()));
            }
            refreshPublicKeyCache();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize ES256 signing key service", e);
        }
    }

    public synchronized void refreshPublicKeyCache() {
        List<SigningKeyMeta> rows = listKeys();
        Map<String, ECKey> loaded = new ConcurrentHashMap<>();
        for (SigningKeyMeta meta : rows) {
            if ("REVOKED".equals(meta.status())) continue;
            try {
                ECKey pub = ECKey.parse(meta.publicJwkJson()).toPublicJWK();
                loaded.put(meta.kid(), pub);
            } catch (ParseException e) {
                log.warn("Skipping invalid public JWK for kid={}", meta.kid());
            }
        }
        publicKeysByKid.clear();
        publicKeysByKid.putAll(loaded);
    }

    public String getActiveKid() {
        return activeSigningKey.getKeyID();
    }

    public String signClaimsJson(String claimsJson) {
        try {
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.ES256)
                    .keyID(activeSigningKey.getKeyID())
                    .type(new JOSEObjectType(JWS_TYPE))
                    .build();
            JWSObject jws = new JWSObject(header, new Payload(claimsJson));
            jws.sign(new ECDSASigner(activeSigningKey));
            return jws.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Failed to sign JWS ticket payload", e);
        }
    }

    /**
     * Strictly verifies compact ES256 JWS against locally trusted public keys only.
     * Never follows jku/x5u URLs from scanned content.
     */
    public VerifiedJws verifyCompact(String compactJws) {
        if (compactJws == null || compactJws.isBlank()) {
            throw ApiException.badRequest("EMPTY_QR", "Scanned content is empty.");
        }
        if (compactJws.length() > 4096) {
            throw ApiException.badRequest("PAYLOAD_TOO_LARGE", "Scanned token exceeds maximum allowed demo size (4096 chars).");
        }
        String trimmed = compactJws.trim();
        String[] parts = trimmed.split("\\.");
        if (parts.length != 3) {
            throw ApiException.badRequest("INVALID_FORMAT", "Input is not a valid RailSecure demo JWS token.");
        }

        final JWSObject jws;
        try {
            jws = JWSObject.parse(trimmed);
        } catch (ParseException e) {
            throw ApiException.badRequest("MALFORMED_JWS", "Malformed JWS compact serialization.");
        }

        JWSHeader header = jws.getHeader();
        if (!JWSAlgorithm.ES256.equals(header.getAlgorithm())) {
            throw ApiException.badRequest("DISALLOWED_ALGORITHM", "Only ES256 signatures are accepted.");
        }
        if (header.getJWKURL() != null || header.getX509CertURL() != null || header.getJWK() != null) {
            throw ApiException.badRequest("UNTRUSTED_KEY_REFERENCE", "Embedded key URLs or JWKs are rejected.");
        }
        if (header.getType() == null || !JWS_TYPE.equals(header.getType().toString())) {
            throw ApiException.badRequest("INVALID_TOKEN_TYPE", "Token is outside the RailSecure demo format.");
        }
        String kid = header.getKeyID();
        if (kid == null || kid.isBlank()) {
            throw ApiException.badRequest("MISSING_KID", "Token header is missing key identifier (kid).");
        }

        ECKey pubKey = publicKeysByKid.get(kid);
        if (pubKey == null) {
            refreshPublicKeyCache();
            pubKey = publicKeysByKid.get(kid);
        }
        if (pubKey == null) {
            throw new KeyNotTrustedException("UNKNOWN_KEY", "Signing key '" + kid + "' is unknown or revoked.");
        }

        try {
            boolean ok = jws.verify(new ECDSAVerifier(pubKey));
            if (!ok) {
                throw new SignatureInvalidException("ALTERED_SIGNATURE", "Digital signature verification failed.");
            }
        } catch (JOSEException e) {
            throw new SignatureInvalidException("ALTERED_SIGNATURE", "Digital signature could not be verified.");
        }

        Map<String, Object> claims = jws.getPayload().toJSONObject();
        if (claims == null) {
            throw ApiException.badRequest("INVALID_PAYLOAD", "Token payload is not valid JSON.");
        }
        if (!props.issuer().equals(claims.get("iss"))) {
            throw ApiException.badRequest("INVALID_ISSUER", "Token issuer is outside the demo allowlist.");
        }
        if (!props.audience().equals(claims.get("aud"))) {
            throw ApiException.badRequest("INVALID_AUDIENCE", "Token audience does not match this verifier.");
        }
        return new VerifiedJws(kid, claims, trimmed);
    }

    public List<SigningKeyMeta> listKeys() {
        return jdbc.query("""
                SELECT kid, algorithm, status, valid_from, valid_until, public_jwk_json, notes
                FROM signing_keys ORDER BY created_at DESC
                """, (rs, i) -> new SigningKeyMeta(
                rs.getString("kid"),
                rs.getString("algorithm"),
                rs.getString("status"),
                rs.getTimestamp("valid_from").toInstant(),
                rs.getTimestamp("valid_until") == null ? null : rs.getTimestamp("valid_until").toInstant(),
                rs.getString("public_jwk_json"),
                rs.getString("notes")
        ));
    }

    public Map<String, Object> getPublicJwks() {
        List<com.nimbusds.jose.jwk.JWK> jwks = new ArrayList<>();
        for (SigningKeyMeta meta : listKeys()) {
            if ("REVOKED".equals(meta.status())) continue;
            try {
                jwks.add(ECKey.parse(meta.publicJwkJson()).toPublicJWK());
            } catch (ParseException ignored) {}
        }
        return new JWKSet(jwks).toJSONObject();
    }

    public synchronized SigningKeyMeta rotateKey(String notes) {
        try {
            String newKid = "rs-demo-es256-" + System.currentTimeMillis();
            ECKey nextKey = new ECKeyGenerator(Curve.P_256)
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.ES256)
                    .keyID(newKid)
                    .generate();

            // Mark previous active key VERIFY_ONLY for graceful overlap
            String oldKid = activeSigningKey.getKeyID();
            jdbc.update("UPDATE signing_keys SET status = 'VERIFY_ONLY' WHERE kid = ?", oldKid);

            Path dir = Path.of(props.keysDir() == null ? "./data/keys" : props.keysDir());
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("es256-active-key.json"), nextKey.toJSONString());
            // Keep archived public metadata only in DB; keep old key file backup local only
            Files.writeString(dir.resolve(oldKid + ".archived.json"), activeSigningKey.toJSONString());

            String pubJson = nextKey.toPublicJWK().toJSONString();
            jdbc.update("""
                    INSERT INTO signing_keys (kid, algorithm, public_jwk_json, status, valid_from, notes)
                    VALUES (?, 'ES256', ?, 'ACTIVE', ?, ?)
                    """, newKid, pubJson, Timestamp.from(Instant.now()),
                    notes == null || notes.isBlank() ? "Rotated ES256 signing key" : notes.trim());

            activeSigningKey = nextKey;
            refreshPublicKeyCache();
            log.info("Rotated active ES256 key from {} to {} (previous remains VERIFY_ONLY)", oldKid, newKid);
            return listKeys().stream().filter(k -> k.kid().equals(newKid)).findFirst().orElseThrow();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to rotate signing key", e);
        }
    }

    public void revokeKey(String kid, String notes) {
        if (kid.equals(activeSigningKey.getKeyID())) {
            throw ApiException.badRequest("CANNOT_REVOKE_ACTIVE", "Rotate to a new active key before revoking this key.");
        }
        int n = jdbc.update("UPDATE signing_keys SET status = 'REVOKED', valid_until = NOW(), notes = ? WHERE kid = ?",
                notes, kid);
        if (n == 0) throw ApiException.notFound("KEY_NOT_FOUND", "Key ID not found.");
        refreshPublicKeyCache();
    }

    public static class KeyNotTrustedException extends RuntimeException {
        public final String code;
        public KeyNotTrustedException(String code, String message) { super(message); this.code = code; }
    }

    public static class SignatureInvalidException extends RuntimeException {
        public final String code;
        public SignatureInvalidException(String code, String message) { super(message); this.code = code; }
    }
}
