package com.krikbuzz.app;

import com.krikbuzz.core.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** HTTP contract. Controllers only translate; the rules live in the core package. */
@RestController
@RequestMapping("/api")
public class Api {
    public record Credentials(String email, String password, String name) {}
    public record PredictionBody(Integer innings, Integer over, String bucket) {}
    public record ChatBody(String text) {}
    public record AskBody(String question) {}
    public record SimulateBody(Integer balls) {}
    public record PushBody(String endpoint) {}

    private final Auth auth;
    private final MatchService service;
    private final Store store;
    private final WebPush push;

    public Api(Auth auth, MatchService service, Store store, WebPush push) {
        this.auth = auth; this.service = service; this.store = store; this.push = push;
    }

    @GetMapping("/health")
    public Map<String, String> health() { return Map.of("status", "ok"); }

    @PostMapping("/auth/signup")
    public Map<String, Object> signup(@RequestBody Credentials c) { return auth.signup(c.email(), c.password(), c.name()); }

    @PostMapping("/auth/login")
    public Map<String, Object> login(@RequestBody Credentials c) { return auth.login(c.email(), c.password()); }

    @GetMapping("/matches")
    public Map<String, Object> matches() {
        List<Object> list = service.matches.values().stream().map(m -> {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", m.id()); o.put("title", m.title()); o.put("live", m.auto());
            o.put("score", service.card(m.id()).summary());
            return (Object) o;
        }).toList();
        return Map.of("matches", list);
    }

    @GetMapping("/matches/{id}/scorecard")
    public Map<String, Object> scorecard(@PathVariable("id") String id) { return service.card(id).view(); }

    @GetMapping("/matches/{id}/balls")
    public Map<String, Object> balls(@PathVariable("id") String id,
                                     @RequestParam(name = "since", defaultValue = "0") long since) {
        service.card(id); // 404 for unknown matches
        return Map.of("balls", store.ballsSince(id, since, Integer.MAX_VALUE).stream().map(MatchService::ballMap).toList());
    }

    @GetMapping("/matches/{id}/over")
    public Map<String, Object> openOver(@PathVariable("id") String id) { return service.openOver(id); }

    @PostMapping("/matches/{id}/predictions")
    public Map<String, Object> predict(@PathVariable("id") String id, @RequestBody PredictionBody p,
                                       @RequestHeader(name = "Authorization", required = false) String header) {
        return service.predict(auth.require(header), id, p.innings(), p.over(), p.bucket());
    }

    @GetMapping("/matches/{id}/leaderboard")
    public Map<String, Object> leaderboard(@PathVariable("id") String id) {
        service.card(id);
        return Map.of("leaderboard", store.leaderboard(id, 50));
    }

    @GetMapping("/matches/{id}/chat")
    public Map<String, Object> chatHistory(@PathVariable("id") String id) {
        service.card(id);
        // user ids stay private
        return Map.of("messages", store.recentChat(id, 50).stream()
                .map(c -> Map.of("id", c.id(), "name", c.name(), "text", c.text(), "ts", c.ts())).toList());
    }

    @PostMapping("/matches/{id}/chat")
    public Map<String, Object> chat(@PathVariable("id") String id, @RequestBody ChatBody body,
                                    @RequestHeader(name = "Authorization", required = false) String header) {
        Store.Chat c = service.chat(auth.require(header), id, body.text());
        return Map.of("ok", true, "id", c.id(), "text", c.text(), "ts", c.ts());
    }

    /** Open to anonymous fans, rate limited by account or address. */
    @PostMapping("/matches/{id}/ask")
    public AskEngine.Answer ask(@PathVariable("id") String id, @RequestBody AskBody body, HttpServletRequest request,
                                @RequestHeader(name = "Authorization", required = false) String header) {
        String caller = header == null ? "ip:" + request.getRemoteAddr() : auth.require(header).id();
        return service.ask(caller, id, body.question());
    }

    @PostMapping("/matches/{id}/simulate")
    public Map<String, Object> simulate(@PathVariable("id") String id, @RequestBody(required = false) SimulateBody body,
                                        @RequestHeader(name = "Authorization", required = false) String header) {
        auth.requireAdmin(header);
        int n = body == null || body.balls() == null ? 1 : Math.max(1, Math.min(36, body.balls()));
        List<Object> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(MatchService.ballMap(service.deliver(id)));
        return Map.of("balls", out);
    }

    @GetMapping(value = "/matches/{id}/summaries", produces = "application/json")
    public String summaries(@PathVariable("id") String id) {
        service.card(id);
        return "{\"summaries\":[" + String.join(",", store.summaries(id, 6)) + "]}";
    }

    @GetMapping("/push/key")
    public Map<String, String> pushKey() { return Map.of("publicKey", push.publicKey()); }

    @PostMapping("/matches/{id}/push")
    public Map<String, Object> subscribe(@PathVariable("id") String id, @RequestBody PushBody body,
                                         @RequestHeader(name = "Authorization", required = false) String header) {
        auth.require(header);
        service.card(id);
        push.subscribe(id, body.endpoint());
        return Map.of("ok", true);
    }

    @GetMapping("/matches/{id}/last-wicket")
    public Map<String, Object> lastWicket(@PathVariable("id") String id) {
        service.card(id);
        Ball w = store.lastWicket(id);
        return w == null ? Map.of() : MatchService.ballMap(w);
    }
}
