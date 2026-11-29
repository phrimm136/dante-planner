package org.danteplanner.backend.service.oauth;
import org.danteplanner.backend.auth.oauth.OAuthStateService;

import tools.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import org.danteplanner.backend.shared.config.JwtProperties;
import org.danteplanner.backend.auth.oauth.OAuthStateService.OAuthStateCheck;
import org.danteplanner.backend.auth.oauth.OAuthStateService.OAuthTransaction;
import org.danteplanner.backend.auth.token.AesGcmCipher;
import org.danteplanner.backend.support.TestJwt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.Date;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link OAuthStateService}.
 *
 * <p>Verifies the seal/open round-trip and, critically, that {@link OAuthStateService#open}
 * fails closed on every tamper, wrong-signer, expiry, and absence path — the guarantee the
 * login-fixation defense and verifier confidentiality rest on.</p>
 */
class OAuthStateServiceTest {

    private static final String TX_CLAIM = "tx";
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final JwtProperties SHARED_KEYS = new TestJwt().properties();
    private static final KeyPair FOREIGN_KEY_PAIR = generateKeyPair();

    private OAuthStateService stateService;
    private AesGcmCipher aesGcmCipher;
    private ObjectMapper objectMapper;
    private SecretKey aesKey;
    private PrivateKey signingKey;

    @BeforeEach
    void setUp() throws Exception {
        signingKey = SHARED_KEYS.getPrivateKey();

        byte[] aesKeyBytes = new byte[32];
        new SecureRandom().nextBytes(aesKeyBytes);
        aesKey = new SecretKeySpec(aesKeyBytes, "AES");

        JwtProperties jwtProperties = new JwtProperties(SHARED_KEYS.getPrivateKey(), SHARED_KEYS.getPublicKey(),
                aesKey, 900000L, 604800000L);

        aesGcmCipher = new AesGcmCipher();
        objectMapper = new ObjectMapper();
        stateService = new OAuthStateService(jwtProperties, objectMapper, aesGcmCipher, Clock.systemUTC());
    }

    private static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void open_WhenSealedByService_ReturnsSameTransaction() {
        String state = "state-abc";
        String verifier = "verifier-xyz";
        String returnTo = "http://localhost:5173/planner/1";

        assertThat(stateService.open(stateService.seal(state, verifier, returnTo)))
                .isEqualTo(new OAuthStateCheck.Opened(new OAuthTransaction(state, verifier, returnTo)));
    }

    @Test
    void open_WhenNull_IsMissing() {
        assertThat(stateService.open(null)).isInstanceOf(OAuthStateCheck.Missing.class);
    }

    @Test
    void open_WhenBlank_IsMissing() {
        assertThat(stateService.open("   ")).isInstanceOf(OAuthStateCheck.Missing.class);
    }

    @Test
    void open_WhenTampered_IsRejected() {
        String sealed = stateService.seal("state", "verifier", "http://localhost");
        // Corrupt a character mid-payload so the signed content changes (flipping the final
        // signature char only touches unused base64 bits and can still verify).
        int mid = sealed.length() / 2;
        char current = sealed.charAt(mid);
        char swapped = current == 'a' ? 'b' : 'a';
        String tampered = sealed.substring(0, mid) + swapped + sealed.substring(mid + 1);

        assertThat(stateService.open(tampered)).isInstanceOf(OAuthStateCheck.Rejected.class);
    }

    @Test
    void open_WhenSignedByForeignKey_IsRejected() throws Exception {
        PrivateKey foreignKey = FOREIGN_KEY_PAIR.getPrivate();

        String foreignToken = Jwts.builder()
                .claim(TX_CLAIM, encryptTx("state", "verifier"))
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 90_000L))
                .signWith(foreignKey, SignatureAlgorithm.RS256)
                .compact();

        assertThat(stateService.open(foreignToken)).isInstanceOf(OAuthStateCheck.Rejected.class);
    }

    @Test
    void open_WhenExpired_IsRejected() throws Exception {
        Date past = new Date(System.currentTimeMillis() - 1_000L);
        String expiredToken = Jwts.builder()
                .claim(TX_CLAIM, encryptTx("state", "verifier"))
                .issuedAt(new Date(System.currentTimeMillis() - 120_000L))
                .expiration(past)
                .signWith(signingKey, SignatureAlgorithm.RS256)
                .compact();

        assertThat(stateService.open(expiredToken)).isInstanceOf(OAuthStateCheck.Rejected.class);
    }

    @Test
    void generateCodeChallenge_WhenGivenVerifier_ReturnsS256Hash() throws Exception {
        String verifier = stateService.generateCodeVerifier();

        byte[] expected = java.security.MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(java.nio.charset.StandardCharsets.US_ASCII));

        assertThat(stateService.generateCodeChallenge(verifier))
                .isEqualTo(URL_ENCODER.encodeToString(expected));
    }

    /**
     * Builds a {@code tx} claim with the service's exact encoding so hand-crafted
     * (foreign-signed, expired) tokens are otherwise well-formed.
     */
    private String encryptTx(String state, String verifier) throws Exception {
        byte[] json = objectMapper.writeValueAsBytes(new OAuthTransaction(state, verifier, "http://localhost"));
        return URL_ENCODER.encodeToString(aesGcmCipher.encrypt(aesKey, json));
    }
}
