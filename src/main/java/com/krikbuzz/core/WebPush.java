package com.krikbuzz.core;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.time.Duration;
import java.util.Base64;

/**
 * Web Push with VAPID (RFC 8292). The push carries no payload, so no encryption is needed:
 * the service worker wakes up and asks our API for the latest wicket.
 */
public class WebPush {
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private final Store store;
    private final PrivateKey privateKey;
    private final String publicKey, subject;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public WebPush(Store store, String subject) {
        this.store = store; this.subject = subject;
        try {
            // the key pair is persisted so existing subscriptions survive restarts
            if (store.getSetting("vapid.private") == null) {
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                g.initialize(new ECGenParameterSpec("secp256r1"));
                KeyPair pair = g.generateKeyPair();
                var w = ((ECPublicKey) pair.getPublic()).getW();
                byte[] raw = new byte[65];
                raw[0] = 4;
                copy32(w.getAffineX(), raw, 1); copy32(w.getAffineY(), raw, 33);
                store.putSetting("vapid.public", B64.encodeToString(raw));
                store.putSetting("vapid.private", B64.encodeToString(pair.getPrivate().getEncoded()));
            }
            publicKey = store.getSetting("vapid.public");
            privateKey = KeyFactory.getInstance("EC").generatePrivate(
                    new PKCS8EncodedKeySpec(Base64.getUrlDecoder().decode(store.getSetting("vapid.private"))));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    private static void copy32(BigInteger v, byte[] out, int at) {
        byte[] b = v.toByteArray();
        int n = Math.min(32, b.length);
        System.arraycopy(b, b.length - n, out, at + 32 - n, n);
    }

    public String publicKey() { return publicKey; }

    /** Only real push services: otherwise anyone could make this server call arbitrary URLs. */
    public void subscribe(String matchId, String endpoint) {
        try {
            URI u = URI.create(endpoint);
            String h = u.getHost();
            if (!"https".equals(u.getScheme()) || endpoint.length() > 600 || !(h.equals("fcm.googleapis.com")
                    || h.endsWith(".push.services.mozilla.com") || h.equals("web.push.apple.com") || h.endsWith(".notify.windows.com")))
                throw new ApiException(400, "Unsupported push endpoint");
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw new ApiException(400, "Unsupported push endpoint"); }
        store.addSubscription(matchId, endpoint);
    }

    public void notifyAll(String matchId) {
        for (String endpoint : store.subscriptions(matchId)) {
            URI u = URI.create(endpoint);
            HttpRequest req = HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(5))
                    .header("TTL", "60").header("Urgency", "high")
                    .header("Authorization", "vapid t=" + jwt(u.getScheme() + "://" + u.getHost()) + ", k=" + publicKey)
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            http.sendAsync(req, HttpResponse.BodyHandlers.discarding()).thenAccept(r -> {
                if (r.statusCode() == 404 || r.statusCode() == 410) store.removeSubscription(endpoint);
            });
        }
    }

    String jwt(String audience) {
        try {
            String head = B64.encodeToString("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
            String body = B64.encodeToString(("{\"aud\":\"" + audience + "\",\"exp\":" + (System.currentTimeMillis() / 1000 + 43200)
                    + ",\"sub\":\"" + subject + "\"}").getBytes(StandardCharsets.UTF_8));
            Signature s = Signature.getInstance("SHA256withECDSAinP1363Format");
            s.initSign(privateKey);
            s.update((head + "." + body).getBytes(StandardCharsets.UTF_8));
            return head + "." + body + "." + B64.encodeToString(s.sign());
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
}
