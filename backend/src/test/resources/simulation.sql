BEGIN;
INSERT INTO orbit_topic(topic_id,engine) VALUES ('finance','DSH_AGENT');
INSERT INTO orbit_release(topic_id,version,image,skills,audience) VALUES ('finance',1,'finance-v1','',''), ('finance',2,'finance-v1','','');
CREATE TABLE simulated_execution (
 run_id text PRIMARY KEY, sandbox_id text NOT NULL, input_text text,
 result text NOT NULL CHECK(result IN ('RUNNING','COMPLETED','CANCELLED','FAILED'))
);
CREATE UNIQUE INDEX one_simulated_task ON simulated_execution(sandbox_id) WHERE result='RUNNING';
COMMIT;
