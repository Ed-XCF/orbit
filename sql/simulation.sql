BEGIN;
INSERT INTO orbit_topic(topic_id,engine) VALUES ('finance','SIMULATOR');
CREATE TABLE simulated_execution (
 run_id text PRIMARY KEY, sandbox_id text NOT NULL, input_text text,
 result text NOT NULL CHECK(result IN ('RUNNING','COMPLETED','CANCELLED','FAILED'))
);
CREATE UNIQUE INDEX one_simulated_task ON simulated_execution(sandbox_id) WHERE result='RUNNING';
COMMIT;
