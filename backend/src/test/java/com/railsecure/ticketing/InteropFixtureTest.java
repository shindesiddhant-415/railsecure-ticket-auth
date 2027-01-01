package com.railsecure.ticketing;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies the shared cross-platform ES256 interoperability fixture
 * identically in Java (Nimbus) and Browser TypeScript (jose/WebCrypto).
 */
class InteropFixtureTest {

    @Test
    void verifiesSharedEs256FixtureInJava() throws Exception {
        Path fixturePath = Path.of("../tests/interop/es256-ticket-fixture.json");
        assertTrue(Files.exists(fixturePath), "Shared interop fixture must exist");
        String raw = Files.readString(fixturePath);
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(raw);

        ECKey pub = ECKey.parse(json.get("publicJwk").toString());
        String validCompact = json.get("validCompactJws").asText();
        String tamperedCompact = json.get("tamperedCompactJws").asText();

        JWSObject valid = JWSObject.parse(validCompact);
        assertEquals(JWSAlgorithm.ES256, valid.getHeader().getAlgorithm());
        assertEquals("railsecure-demo+jws", valid.getHeader().getType().toString());
        assertTrue(valid.verify(new ECDSAVerifier(pub)), "Valid fixture JWS must verify in Java");
        assertEquals("railsecure-demo.local", valid.getPayload().toJSONObject().get("iss"));
        assertEquals("railsecure-verifier-demo", valid.getPayload().toJSONObject().get("aud"));

        JWSObject tampered = JWSObject.parse(tamperedCompact);
        assertFalse(tampered.verify(new ECDSAVerifier(pub)), "Tampered fixture JWS must fail in Java");
    }
}
