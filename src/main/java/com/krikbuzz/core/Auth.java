package com.krikbuzz.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.regex.Pattern;

/** Password hashing (PBKDF2, salted) and signed bearer tokens (HMAC-SHA256 JWT). JDK only. */
public class Auth {
    private static final int ITERATIONS = 120_000;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Store store;
    private final byte[] secret;
    private final Limiter failedLogins;

    public Auth(Store store, String secret, Limiter failedLogins) {
        if (secret == null || secret.length() < 32) throw new IllegalArgumentException("JWT_SECRET must be at least 32 characters");
        this.store = store; this.secret = secret.getBytes(StandardCharsets.UTF_8); this.failedLogins = failedLogins;
    }

    public Map<String, Object> signup(String email, String password, String name) {
        email = email == null ? "" : email.trim().toLowerCase();
        name = name == null ? "" : name.trim();
        if (email.length() > 200 || !EMAIL.matcher(email).matches()) throw new ApiException(400, "Enter a valid email");
        if (password == null || password.length() < 6 || password.length() > 200) throw new ApiException(400, "Password needs at least 6 characters");
        if (name.isEmpty() || name.length() > 40) throw new ApiException(400, "Name must be 1-40 characters");
        // the role is decided here, never read from the request
        Store.User user = new Store.User(UUID.randomUUID().toString(), email, name, hash(password), "fan");
        if (!store.createUser(user)) throw new ApiException(409, "That email is already registered");
        return session(user);
    }

    public Map<String, Object> login(String email, String password) {
        email = email == null ? "" : email.trim().toLowerCase();
        if (password == null || password.length() > 200) throw new ApiException(401, "Wrong email or password");
        Store.User user = store.userByEmail(email);
        if (user == null || !verify(password, user.passwordHash())) {
            if (!failedLogins.allow("login:" + email)) throw new ApiException(429, "Too many attempts, wait a minute");
            throw new ApiException(401, "Wrong email or password");
        }
        return session(user);
    }

    /** Creates the admin from environment variables on first start. */
    public void ensureAdmin(String email, String password) {
        if (email == null || email.isBlank() || password == null || password.length() < 8) return;
        store.createUser(new Store.User(UUID.randomUUID().toString(), email.trim().toLowerCase(), "Admin", hash(password), "admin"));
    }

    private Map<String, Object> session(Store.User u) {
        return Map.of("token", token(u.id(), System.currentTimeMillis() / 1000 + 7 * 86400),
                "user", Map.of("id", u.id(), "email", u.email(), "name", u.name(), "role", u.role()));
    }

    String token(String userId, long expiresAtSeconds) {
        String head = B64.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String body = B64.encodeToString(("{\"sub\":\"" + userId + "\",\"exp\":" + expiresAtSeconds + "}").getBytes(StandardCharsets.UTF_8));
        return head + "." + body + "." + sign(head + "." + body);
    }

    /** Resolves an "Authorization: Bearer x" header. The role is read from the database, not the token. */
    public Store.User require(String header) {
        if (header == null || !header.startsWith("Bearer ")) throw new ApiException(401, "Log in first");
        String[] p = header.substring(7).trim().split("\\.");
        if (p.length != 3 || !MessageDigest.isEqual(sign(p[0] + "." + p[1]).getBytes(), p[2].getBytes()))
            throw new ApiException(401, "Invalid token");
        try {
            JsonNode body = JSON.readTree(Base64.getUrlDecoder().decode(p[1]));
            if (body.get("exp").asLong() < System.currentTimeMillis() / 1000) throw new ApiException(401, "Session expired");
            Store.User u = store.userById(body.get("sub").asText());
            if (u == null) throw new ApiException(401, "Invalid token");
            return u;
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw new ApiException(401, "Invalid token"); }
    }

    public Store.User requireAdmin(String header) {
        Store.User u = require(header);
        if (!"admin".equals(u.role())) throw new ApiException(403, "Admins only");
        return u;
    }

    private String sign(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return B64.encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static String hash(String password) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        return B64.encodeToString(salt) + ":" + B64.encodeToString(pbkdf2(password, salt));
    }

    static boolean verify(String password, String stored) {
        String[] p = stored.split(":");
        return MessageDigest.isEqual(pbkdf2(password, Base64.getUrlDecoder().decode(p[0])), Base64.getUrlDecoder().decode(p[1]));
    }

    private static byte[] pbkdf2(String password, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
