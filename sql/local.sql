BEGIN;
INSERT INTO orbit_topic(topic_id,engine) VALUES ('finance','dsh-agent'),('contracts','dsh-agent');
INSERT INTO orbit_member VALUES ('finance','alice'),('finance','bob'),('contracts','alice');
INSERT INTO orbit_release(topic_id,version,image,skills,audience,deny_input,deny_output)
VALUES ('finance',1,'finance-v1','核对发票','invoice-mcp','投资建议','禁止交付'),
('contracts',1,'contracts-v1','检查合同','contract-mcp','投资建议','禁止交付');
COMMIT;
