CREATE TABLE IF NOT EXISTS profiles (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 email text UNIQUE NOT NULL,
 role text NOT NULL CHECK (role IN ('owner','user','premium','legacy')),
 blocked boolean NOT NULL DEFAULT false,
 limits jsonb NOT NULL DEFAULT '{}',
 revision bigint NOT NULL DEFAULT 0,
 requested boolean NOT NULL DEFAULT false,
 factor bytea, last_step bigint NOT NULL DEFAULT -1,
 created timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS one_owner ON profiles(role) WHERE role='owner';
CREATE TABLE IF NOT EXISTS config (id int PRIMARY KEY CHECK(id=1), registration boolean NOT NULL DEFAULT false);
INSERT INTO config(id) VALUES(1) ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS access_tokens (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, uid bigint NOT NULL REFERENCES profiles,
 kind text NOT NULL, hash bytea UNIQUE NOT NULL,
 created timestamptz NOT NULL DEFAULT now(), expires timestamptz, revoked boolean NOT NULL DEFAULT false
);
CREATE TABLE IF NOT EXISTS challenges (
 hash bytea PRIMARY KEY, kind text NOT NULL, email text NOT NULL, expires timestamptz NOT NULL
);
CREATE TABLE IF NOT EXISTS daily (
 uid bigint REFERENCES profiles, day date NOT NULL DEFAULT (now() AT TIME ZONE 'UTC')::date,
 metric text NOT NULL, amount bigint NOT NULL DEFAULT 0, PRIMARY KEY(uid,day,metric)
);
CREATE TABLE IF NOT EXISTS blocks (
 uid bigint REFERENCES profiles, digest text NOT NULL, payload bytea NOT NULL,
 bytes int NOT NULL, created timestamptz DEFAULT now(), PRIMARY KEY(uid,digest)
);
CREATE TABLE IF NOT EXISTS snapshots (
 uid bigint REFERENCES profiles, version bigint NOT NULL, device bigint REFERENCES access_tokens,
 created timestamptz NOT NULL DEFAULT now(), parts text[] NOT NULL, bytes bigint NOT NULL,
 PRIMARY KEY(uid,version)
);
CREATE INDEX IF NOT EXISTS sessions_by_profile ON access_tokens(uid);
CREATE INDEX IF NOT EXISTS recent_snapshots ON snapshots(uid,created);
