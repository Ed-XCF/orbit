package io.github.orbit.guardrail;

import org.springframework.data.annotation.Id;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.data.repository.Repository;

interface RegistryRepository extends Repository<RegistryRepository.Registry, Integer> {
  @Table("orbit_mcp")
  record Registry(@Id int id, long revision, String catalog) {}

  @Query("select id,mcp_revision as revision,mcp_catalog as catalog from orbit_mcp where id=1")
  Registry registry();

  @Query("select id from orbit_mcp where id=1 for update")
  int lockRegistry();

  @Modifying
  @Query(
      "update orbit_mcp set mcp_revision=mcp_revision+1,mcp_catalog=:catalog where id=1 and"
          + " mcp_revision=:revision")
  int register(long revision, String catalog);
}
