package io.github.orbit.sandbox;

import java.util.Optional;
import org.springframework.data.annotation.Id;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.data.repository.Repository;

interface ExecutionRepository extends Repository<ExecutionRepository.Execution, String> {
  @Table("simulated_execution")
  record Execution(@Id String runId, String sandboxId, String inputText, Engine.Result result) {}

  @Modifying
  @Query(
      """
      insert into simulated_execution(run_id,sandbox_id,input_text,result)
      values(:id,:box,:input,'RUNNING') on conflict(run_id) do nothing
      """)
  void start(String id, String box, String input);

  @Modifying
  @Query(
      """
      insert into simulated_execution(run_id,sandbox_id,result) values(:id,:box,'CANCELLED')
      on conflict(run_id) do update set result='CANCELLED'
      where simulated_execution.sandbox_id=excluded.sandbox_id
      and simulated_execution.result='RUNNING'
      """)
  void cancel(String id, String box);

  @Modifying
  @Query(
      """
      update simulated_execution set result='COMPLETED'
      where run_id=:id and sandbox_id=:box and result='RUNNING'
      """)
  void complete(String id, String box);

  @Query("select * from simulated_execution where run_id=:id")
  Optional<Execution> lookup(String id);
}
