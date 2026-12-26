package com.krikbuzz.app;

import com.krikbuzz.core.Ball;
import com.krikbuzz.core.MatchService;
import com.krikbuzz.core.Store;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** Plain SQL that runs on Postgres (production) and H2 (local). All values are bound parameters. */
public class JdbcStore implements Store {
    private final JdbcTemplate db;
    public JdbcStore(JdbcTemplate db) { this.db = db; }

    private static final RowMapper<User> USER = (r, n) -> new User(r.getString("id"), r.getString("email"),
            r.getString("name"), r.getString("password_hash"), r.getString("role"));
    private static final RowMapper<Ball> BALL = (r, n) -> new Ball(r.getString("match_id"), r.getLong("seq"), r.getInt("game"),
            r.getInt("innings"), r.getInt("over_no"), r.getInt("ball_no"), r.getString("batting_team"), r.getString("batter"),
            r.getString("non_striker"), r.getString("bowler"), r.getInt("runs_bat"), r.getInt("extras"), r.getString("extra_type"),
            r.getString("wicket_type"), r.getString("commentary"), r.getString("commentary_source"), r.getLong("ts"));

    private static <T> T first(List<T> rows) { return rows.isEmpty() ? null : rows.get(0); }

    private boolean insert(String sql, Object... args) {
        try { db.update(sql, args); return true; } catch (DuplicateKeyException e) { return false; }
    }

    @Override public boolean createUser(User u) {
        return insert("INSERT INTO users(id,email,name,password_hash,role) VALUES (?,?,?,?,?)",
                u.id(), u.email(), u.name(), u.passwordHash(), u.role());
    }
    @Override public User userByEmail(String email) { return first(db.query("SELECT * FROM users WHERE email=?", USER, email)); }
    @Override public User userById(String id) { return first(db.query("SELECT * FROM users WHERE id=?", USER, id)); }

    @Override public void addBall(Ball b) {
        db.update("INSERT INTO balls(match_id,seq,game,innings,over_no,ball_no,batting_team,batter,non_striker,bowler,"
                + "runs_bat,extras,extra_type,wicket_type,commentary,commentary_source,ts) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                b.matchId(), b.seq(), b.game(), b.innings(), b.over(), b.ball(), b.battingTeam(), b.batter(), b.nonStriker(),
                b.bowler(), b.runsBat(), b.extras(), b.extraType(), b.wicketType(), b.commentary(), b.commentarySource(), b.ts());
    }
    @Override public void setCommentary(String matchId, long seq, String text, String source) {
        db.update("UPDATE balls SET commentary=?, commentary_source=? WHERE match_id=? AND seq=?", text, source, matchId, seq);
    }
    @Override public List<Ball> ballsSince(String matchId, long since, int limit) {
        return db.query("SELECT * FROM balls WHERE match_id=? AND seq>? ORDER BY seq LIMIT ?", BALL, matchId, since, limit);
    }
    @Override public List<Ball> gameBalls(String matchId, int game) {
        return db.query("SELECT * FROM balls WHERE match_id=? AND game=? ORDER BY seq", BALL, matchId, game);
    }
    @Override public Ball lastBall(String matchId) {
        return first(db.query("SELECT * FROM balls WHERE match_id=? ORDER BY seq DESC LIMIT 1", BALL, matchId));
    }
    @Override public Ball lastWicket(String matchId) {
        return first(db.query("SELECT * FROM balls WHERE match_id=? AND wicket_type IS NOT NULL ORDER BY seq DESC LIMIT 1", BALL, matchId));
    }

    @Override public boolean addPrediction(Prediction p) {
        return insert("INSERT INTO predictions(user_id,match_id,game,innings,over_no,bucket,created_at) VALUES (?,?,?,?,?,?,?)",
                p.userId(), p.matchId(), p.game(), p.innings(), p.over(), p.bucket(), p.createdAt());
    }
    @Override public void scoreOver(String matchId, int game, int innings, int over, String actual, long cutoff) {
        List<Object[]> updates = db.query("SELECT user_id, bucket, created_at FROM predictions "
                + "WHERE match_id=? AND game=? AND innings=? AND over_no=? AND points IS NULL",
                (r, n) -> new Object[]{r.getLong("created_at") < cutoff ? MatchService.points(r.getString("bucket"), actual) : 0,
                        r.getString("user_id"), matchId, game, innings, over},
                matchId, game, innings, over);
        db.batchUpdate("UPDATE predictions SET points=? WHERE user_id=? AND match_id=? AND game=? AND innings=? AND over_no=?", updates);
    }
    @Override public void voidAfter(String matchId, int game, int innings, int lastOver) {
        db.update("UPDATE predictions SET points=0 WHERE match_id=? AND game=? AND innings=? AND over_no>? AND points IS NULL",
                matchId, game, innings, lastOver);
    }
    @Override public List<Standing> leaderboard(String matchId, int limit) {
        return db.query("SELECT u.id, u.name, COALESCE(SUM(p.points),0) AS pts, "
                + "SUM(CASE WHEN p.points=10 THEN 1 ELSE 0 END) AS correct, COUNT(*) AS total "
                + "FROM predictions p JOIN users u ON u.id=p.user_id WHERE p.match_id=? "
                + "GROUP BY u.id, u.name ORDER BY pts DESC, correct DESC, u.name LIMIT ?",
                (r, n) -> new Standing(r.getString("id"), r.getString("name"), r.getInt("pts"), r.getInt("correct"), r.getInt("total")),
                matchId, limit);
    }

    @Override public void addChat(Chat c) {
        db.update("INSERT INTO chat(id,match_id,user_id,name,body,ts) VALUES (?,?,?,?,?,?)",
                c.id(), c.matchId(), c.userId(), c.name(), c.text(), c.ts());
    }
    @Override public List<Chat> recentChat(String matchId, int limit) {
        return db.query("SELECT * FROM (SELECT * FROM chat WHERE match_id=? ORDER BY ts DESC LIMIT ?) t ORDER BY ts",
                (r, n) -> new Chat(r.getString("id"), r.getString("match_id"), r.getString("user_id"), r.getString("name"),
                        r.getString("body"), r.getLong("ts")), matchId, limit);
    }

    @Override public void addSummary(String matchId, int game, int innings, String json) {
        insert("INSERT INTO summaries(match_id,game,innings,body) VALUES (?,?,?,?)", matchId, game, innings, json);
    }
    @Override public List<String> summaries(String matchId, int limit) {
        return db.query("SELECT body FROM summaries WHERE match_id=? ORDER BY game DESC, innings DESC LIMIT ?",
                (r, n) -> r.getString("body"), matchId, limit);
    }

    @Override public void addSubscription(String matchId, String endpoint) {
        insert("INSERT INTO push_subscriptions(endpoint,match_id) VALUES (?,?)", endpoint, matchId);
    }
    @Override public List<String> subscriptions(String matchId) {
        return db.query("SELECT endpoint FROM push_subscriptions WHERE match_id=?", (r, n) -> r.getString("endpoint"), matchId);
    }
    @Override public void removeSubscription(String endpoint) {
        db.update("DELETE FROM push_subscriptions WHERE endpoint=?", endpoint);
    }

    @Override public String getSetting(String key) {
        return first(db.query("SELECT val FROM settings WHERE name=?", (r, n) -> r.getString("val"), key));
    }
    @Override public void putSetting(String key, String value) {
        // first writer wins, so two instances starting together agree on one VAPID key
        insert("INSERT INTO settings(name,val) VALUES (?,?)", key, value);
    }
}
