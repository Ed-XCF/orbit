BEGIN;
INSERT INTO orbit_topic(topic_id,engine) VALUES ('finance','DSH_AGENT');
INSERT INTO orbit_release(topic_id,version,image,skills,audience) VALUES ('finance',1,'finance-v1','',''), ('finance',2,'finance-v1','','');
UPDATE orbit_release SET relevance_json='{"scope":"财务","clarify_min":0.3,"allow_min":0.8}';
COMMIT;
