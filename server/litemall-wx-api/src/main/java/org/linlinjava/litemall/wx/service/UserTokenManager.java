package org.linlinjava.litemall.wx.service;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import org.linlinjava.litemall.core.jxc.JxcLocalLoginService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

@Service
public class UserTokenManager {
    private static final String ISSUER = "LITEMALL";
    private static final String AUDIENCE = "MINIAPP";

    private final JdbcTemplate jdbc;
    private final Algorithm algorithm;
    private final JWTVerifier verifier;

    public UserTokenManager(JdbcTemplate jdbc, Environment environment,
                            @Value("${JXC_WX_JWT_SECRET:}") String configuredKey) {
        this.jdbc = jdbc;
        byte[] key;
        boolean localOnly = environment.acceptsProfiles(Profiles.of(JxcLocalLoginService.REQUIRED_PROFILE))
                && !environment.acceptsProfiles(Profiles.of(JxcLocalLoginService.PRODUCTION_PROFILES.toArray(String[]::new)));
        if (configuredKey.isBlank() && localOnly) {
            key = new byte[32];
            new SecureRandom().nextBytes(key);
        } else {
            try {
                key = Base64.getDecoder().decode(configuredKey);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("JXC_WX_JWT_SECRET must be valid Base64");
            }
            if (key.length < 32) {
                throw new IllegalStateException("JXC_WX_JWT_SECRET must contain at least 32 random bytes encoded in Base64");
            }
        }
        algorithm = Algorithm.HMAC256(key);
        verifier = JWT.require(algorithm).withIssuer(ISSUER).withAudience(AUDIENCE)
                .withClaimPresence("exp").withClaimPresence("jti").withClaimPresence("userId").build();
    }

    public String generateToken(Integer userId) {
        Instant now = Instant.now();
        Instant expires = now.plus(2, ChronoUnit.HOURS);
        String sessionId = UUID.randomUUID().toString();
        String token = JWT.create().withIssuer(ISSUER).withAudience(AUDIENCE)
                .withJWTId(sessionId).withClaim("userId", userId)
                .withIssuedAt(now).withExpiresAt(expires).sign(algorithm);
        jdbc.update("insert into jxc_wx_session (session_id, user_id, expires_at) values (?, ?, ?)",
                sessionId, userId, expires.getEpochSecond());
        return token;
    }

    public Integer getUserId(String token) {
        DecodedJWT claims = verify(token);
        if (claims == null) {
            return null;
        }
        return jdbc.query("""
                select s.user_id from jxc_wx_session s join litemall_user u on u.id = s.user_id
                where s.session_id = ? and s.user_id = ? and s.expires_at > ?
                  and u.status = 0 and u.deleted = 0
                """, (rs, row) -> rs.getInt(1), claims.getId(), claims.getClaim("userId").asInt(),
                Instant.now().getEpochSecond()).stream().findFirst().orElse(null);
    }

    public void revoke(String token, Integer userId) {
        DecodedJWT claims = verify(token);
        if (claims != null) {
            jdbc.update("delete from jxc_wx_session where session_id = ? and user_id = ?", claims.getId(), userId);
        }
    }

    @Scheduled(fixedDelay = 900_000, initialDelay = 900_000)
    public void removeExpiredSessions() {
        jdbc.update("delete from jxc_wx_session where expires_at <= ?", Instant.now().getEpochSecond());
    }

    private DecodedJWT verify(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            return verifier.verify(token);
        } catch (JWTVerificationException e) {
            return null;
        }
    }
}
