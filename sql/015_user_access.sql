-- Enterprise systems supply business identities. A missing override retains existing access.
CREATE TABLE orbit_user_access (
 topic_id text NOT NULL REFERENCES orbit_topic,
 user_id text NOT NULL,
 enabled boolean NOT NULL,
 PRIMARY KEY(topic_id,user_id)
);
CREATE INDEX orbit_sessions_by_owner ON orbit_session(user_id,session_id);
