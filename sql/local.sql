BEGIN;
INSERT INTO orbit_rule(version,audiences) VALUES(2,'invoice-mcp,contract-mcp');
UPDATE orbit_guard SET active_version=2 WHERE id=1;
INSERT INTO orbit_topic(topic_id,engine) VALUES ('finance','DSH_AGENT'),('contracts','DSH_AGENT');
INSERT INTO orbit_member VALUES ('finance','alice'),('finance','bob'),('contracts','alice');
INSERT INTO orbit_release(topic_id,version,image,skills,audience,deny_input,deny_output)
VALUES ('finance',1,'finance-v1','核对发票','invoice-mcp','投资建议','禁止交付'),
('contracts',1,'contracts-v1','检查合同','contract-mcp','投资建议','禁止交付');
UPDATE orbit_release SET display_name='财务分析',description='核对发票明细，生成财务分析报告。' WHERE topic_id='finance';
UPDATE orbit_release SET display_name='合同审查',description='检查合同条款，识别履约风险。' WHERE topic_id='contracts';
COMMIT;
