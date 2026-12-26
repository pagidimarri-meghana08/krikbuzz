CREATE TABLE IF NOT EXISTS users (
  id VARCHAR(36) PRIMARY KEY, email VARCHAR(200) NOT NULL UNIQUE, name VARCHAR(40) NOT NULL,
  password_hash VARCHAR(200) NOT NULL, role VARCHAR(10) NOT NULL);

CREATE TABLE IF NOT EXISTS balls (
  match_id VARCHAR(20) NOT NULL, seq BIGINT NOT NULL, game INT NOT NULL, innings INT NOT NULL,
  over_no INT NOT NULL, ball_no INT NOT NULL, batting_team VARCHAR(60) NOT NULL, batter VARCHAR(60) NOT NULL,
  non_striker VARCHAR(60) NOT NULL, bowler VARCHAR(60) NOT NULL, runs_bat INT NOT NULL, extras INT NOT NULL,
  extra_type VARCHAR(10), wicket_type VARCHAR(10), commentary VARCHAR(300), commentary_source VARCHAR(10), ts BIGINT NOT NULL,
  PRIMARY KEY (match_id, seq));
CREATE INDEX IF NOT EXISTS balls_game ON balls (match_id, game, seq);

CREATE TABLE IF NOT EXISTS predictions (
  user_id VARCHAR(36) NOT NULL REFERENCES users(id), match_id VARCHAR(20) NOT NULL, game INT NOT NULL,
  innings INT NOT NULL, over_no INT NOT NULL, bucket VARCHAR(5) NOT NULL, created_at BIGINT NOT NULL, points INT,
  PRIMARY KEY (user_id, match_id, game, innings, over_no));
CREATE INDEX IF NOT EXISTS predictions_over ON predictions (match_id, game, innings, over_no);

CREATE TABLE IF NOT EXISTS chat (
  id VARCHAR(36) PRIMARY KEY, match_id VARCHAR(20) NOT NULL, user_id VARCHAR(36) NOT NULL REFERENCES users(id),
  name VARCHAR(40) NOT NULL, body VARCHAR(300) NOT NULL, ts BIGINT NOT NULL);
CREATE INDEX IF NOT EXISTS chat_recent ON chat (match_id, ts);

CREATE TABLE IF NOT EXISTS summaries (
  match_id VARCHAR(20) NOT NULL, game INT NOT NULL, innings INT NOT NULL, body VARCHAR(2000) NOT NULL,
  PRIMARY KEY (match_id, game, innings));

CREATE TABLE IF NOT EXISTS push_subscriptions (endpoint VARCHAR(600) PRIMARY KEY, match_id VARCHAR(20) NOT NULL);
CREATE TABLE IF NOT EXISTS settings (name VARCHAR(40) PRIMARY KEY, val VARCHAR(600) NOT NULL);
