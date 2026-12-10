package com.claimiq;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

final class Support {
    private Support() {}

    static UUID actor(Jwt jwt) { return UUID.fromString(jwt.getSubject()); }
    static String role(Jwt jwt) { return jwt.getClaimAsString("role"); }
    static void allow(Jwt jwt, String... roles) {
        require(List.of(roles).contains(role(jwt)), HttpStatus.FORBIDDEN, "Permission denied");
    }
    static void require(boolean condition, HttpStatus status, String message) {
        if (!condition) throw new ResponseStatusException(status, message);
    }
    static Map<String,Object> one(JdbcTemplate db, String sql, Object... args) {
        return db.queryForList(sql, args).stream().findFirst().orElseThrow(
            () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Resource not found"));
    }
    static String digest(String value) { return digest(value.getBytes(StandardCharsets.UTF_8)); }
    static String digest(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    static void audit(JdbcTemplate db, Jwt jwt, String action, UUID id, String detail) {
        db.update("insert into audit_logs(actor_id,actor_role,action,resource_id,detail,correlation_id) values (?,?,?,?,?,?)",
            jwt == null ? null : actor(jwt), jwt == null ? "SYSTEM" : role(jwt), action, id, detail, UUID.randomUUID());
    }
    static void sendNotification(JdbcTemplate db, Object customer, String message) {
        db.update("insert into notifications(id,user_id,message) values (?,?,?)", UUID.randomUUID(), customer, message);
    }
}
