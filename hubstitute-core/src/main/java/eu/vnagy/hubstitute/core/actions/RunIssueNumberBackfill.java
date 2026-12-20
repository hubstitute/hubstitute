package eu.vnagy.hubstitute.core.actions;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import liquibase.change.custom.CustomTaskChange;
import liquibase.database.Database;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.CustomChangeException;
import liquibase.exception.ValidationErrors;
import liquibase.resource.ResourceAccessor;
import tools.jackson.databind.json.JsonMapper;

/**
 * Liquibase change {@code 0014-run-issue-number-backfill}: gives runs from before {@code
 * workflow_run.issue_number} existed their issue's number, from their event payload (DESIGN.md §8).
 * Plain SQL can't read JSON in a database-independent way.
 */
public class RunIssueNumberBackfill implements CustomTaskChange {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Override
  public void execute(Database database) throws CustomChangeException {
    Connection connection = ((JdbcConnection) database.getConnection()).getUnderlyingConnection();
    try {
      Map<Long, Integer> numbers = new LinkedHashMap<>();
      try (PreparedStatement select =
              connection.prepareStatement(
                  "select id, event_payload from workflow_run"
                      + " where issue_number is null and event_payload is not null");
          ResultSet rows = select.executeQuery()) {
        while (rows.next()) {
          // hubstitute wrote the payload: it's JSON.
          Integer number = WorkflowRun.issueNumber(JSON.readTree(rows.getString(2)));
          if (number != null) {
            numbers.put(rows.getLong(1), number);
          }
        }
      }
      try (PreparedStatement update =
          connection.prepareStatement("update workflow_run set issue_number = ? where id = ?")) {
        for (Map.Entry<Long, Integer> entry : numbers.entrySet()) {
          update.setInt(1, entry.getValue());
          update.setLong(2, entry.getKey());
          update.addBatch();
        }
        update.executeBatch();
      }
    } catch (SQLException e) {
      throw new CustomChangeException(e);
    }
  }

  @Override
  public String getConfirmationMessage() {
    return "Workflow runs have their issue's number";
  }

  @Override
  public void setUp() {}

  @Override
  public void setFileOpener(ResourceAccessor resourceAccessor) {}

  @Override
  public ValidationErrors validate(Database database) {
    return new ValidationErrors();
  }
}
