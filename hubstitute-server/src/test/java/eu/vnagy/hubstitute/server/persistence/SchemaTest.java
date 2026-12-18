package eu.vnagy.hubstitute.server.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.core.persistence.EbeanConfiguration;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import io.ebean.Database;
import io.ebean.DatabaseBuilder;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * Liquibase changesets are written by hand (DESIGN.md §6). This test makes sure they match the
 * Ebean model: it lets Ebean create its own idea of the schema in a separate database schema, and
 * compares both through {@code information_schema}.
 */
class SchemaTest extends IntegrationTest {

  private static final String EBEAN_SCHEMA = "ebean_model";

  @Autowired DataSource dataSource;
  @Autowired JdbcConnectionDetails connection;

  @Test
  void theLiquibaseSchemaMatchesTheEbeanModel() throws SQLException {
    createEbeanSchema();

    assertThat(columns("public")).isEqualTo(columns(EBEAN_SCHEMA));
    assertThat(uniqueConstraints("public")).isEqualTo(uniqueConstraints(EBEAN_SCHEMA));
  }

  /** Ebean's DDL, run against an empty schema of the same database. */
  private void createEbeanSchema() throws SQLException {
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute("drop schema if exists " + EBEAN_SCHEMA + " cascade");
      statement.execute("create schema " + EBEAN_SCHEMA);
    }
    // Ebean's DDL runner commits itself, so auto-commit must be off.
    SingleConnectionDataSource ebeanSchema =
        new SingleConnectionDataSource(
            withCurrentSchema(connection.getJdbcUrl()),
            connection.getUsername(),
            connection.getPassword(),
            true);
    ebeanSchema.setAutoCommit(false);
    try {
      DatabaseBuilder builder =
          Database.builder()
              .name("schema-test")
              .dataSource(ebeanSchema)
              .ddlGenerate(true)
              .ddlRun(true)
              .ddlCreateOnly(true)
              .defaultDatabase(false);
      EbeanConfiguration.ENTITIES.forEach(builder::addClass);
      builder.build().shutdown();
    } finally {
      ebeanSchema.destroy();
    }
  }

  private static String withCurrentSchema(String jdbcUrl) {
    return jdbcUrl + (jdbcUrl.contains("?") ? "&" : "?") + "currentSchema=" + EBEAN_SCHEMA;
  }

  /** Liquibase's own bookkeeping tables aren't part of the model. */
  private List<String> columns(String schema) throws SQLException {
    return query(
        """
        select table_name, column_name, data_type, character_maximum_length, is_nullable,
               is_identity
        from information_schema.columns
        where table_schema = ? and table_name not like 'databasechangelog%'
        order by table_name, column_name
        """,
        schema);
  }

  private List<String> uniqueConstraints(String schema) throws SQLException {
    return query(
        """
        select c.table_name, c.constraint_type,
               string_agg(k.column_name, ',' order by k.ordinal_position)
        from information_schema.table_constraints c
        join information_schema.key_column_usage k
          on k.constraint_schema = c.constraint_schema and k.constraint_name = c.constraint_name
        where c.table_schema = ? and c.constraint_type in ('PRIMARY KEY', 'UNIQUE')
          and c.table_name not like 'databasechangelog%'
        group by c.table_name, c.constraint_name, c.constraint_type
        order by 1, 2, 3
        """,
        schema);
  }

  private List<String> query(String sql, String schema) throws SQLException {
    List<String> rows = new ArrayList<>();
    try (Connection connection = dataSource.getConnection();
        var statement = connection.prepareStatement(sql)) {
      statement.setString(1, schema);
      try (ResultSet result = statement.executeQuery()) {
        int columns = result.getMetaData().getColumnCount();
        while (result.next()) {
          List<String> row = new ArrayList<>();
          for (int i = 1; i <= columns; i++) {
            row.add(result.getString(i));
          }
          rows.add(String.join(" | ", row));
        }
      }
    }
    return rows;
  }
}
