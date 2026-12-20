package eu.vnagy.hubstitute.server.persistence;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.actions.ActionsTestSupport;
import eu.vnagy.hubstitute.server.testsupport.Api;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.DefaultResourceLoader;
import tools.jackson.databind.JsonNode;

/**
 * Runs from before runs had their issue's number (DESIGN.md §8) get it when hubstitute is upgraded:
 * from the event payload they kept. The test makes runs, takes their numbers away as an older
 * hubstitute wouldn't have stored them, and runs the backfill again, as an upgrade would.
 */
@DisabledIf(
    value = eu.vnagy.hubstitute.server.actions.act.ActTest.ENABLED,
    disabledReason = "runs stay queued only without an executor")
class RunIssueNumberMigrationTest extends ActionsTestSupport {

  private static final String JOBS = "jobs:\n  noop:\n    runs-on: ubuntu-latest\n    steps: []\n";
  private static final String BACKFILL = "0014-run-issue-number-backfill";

  @Autowired DataSource dataSource;

  @Test
  void anUpgradeGivesOlderRunsTheirIssuesNumber() throws Exception {
    commit("main", ".github/workflows/issues.yml", "name: Issues\non: issues\n" + JOBS);
    commit("main", ".github/workflows/comments.yml", "name: Comments\non: issue_comment\n" + JOBS);
    commit("main", ".github/workflows/pulls.yml", "name: Pulls\non: pull_request\n" + JOBS);
    commit(
        "main", ".github/workflows/dispatch.yml", "name: Dispatch\non: workflow_dispatch\n" + JOBS);
    Api.Response issue = api().post(repo + "/issues", json("title", "Old"), bearer(owner));
    int number = issue.json().get("number").asInt();
    api().post(repo + "/issues/" + number + "/comments", json("body", "Old too"), bearer(owner));
    local.checkoutNewBranch("feature");
    commit("feature", "feature.txt", "a feature\n");
    int pull =
        api()
            .post(
                repo + "/pulls",
                json("title", "Old pull", "head", "feature", "base", "main"),
                bearer(owner))
            .json()
            .get("number")
            .asInt();
    long dispatch = dispatched("dispatch.yml", "main");

    forgetIssueNumbers();
    assertThat(events(number)).isEmpty();

    upgrade();

    assertThat(events(number)).containsExactly("issue_comment", "issues");
    assertThat(events(pull)).containsExactly("pull_request");
    // A run no issue triggered stays without one.
    assertThat(run(dispatch).get("event").asString()).isEqualTo("workflow_dispatch");
  }

  /** As an older hubstitute left its runs, and its changelog: without the backfill. */
  private void forgetIssueNumbers() throws SQLException {
    try (Connection connection = dataSource.getConnection()) {
      try (PreparedStatement statement =
          connection.prepareStatement("update workflow_run set issue_number = null")) {
        statement.executeUpdate();
      }
      try (PreparedStatement statement =
          connection.prepareStatement("delete from databasechangelog where id = ?")) {
        statement.setString(1, BACKFILL);
        assertThat(statement.executeUpdate()).isEqualTo(1);
      }
    }
  }

  /** Liquibase, as the application runs it at startup. */
  private void upgrade() throws Exception {
    SpringLiquibase liquibase = new SpringLiquibase();
    liquibase.setDataSource(dataSource);
    liquibase.setChangeLog("classpath:db/changelog/db.changelog-master.xml");
    liquibase.setResourceLoader(new DefaultResourceLoader());
    liquibase.afterPropertiesSet();
  }

  private List<String> events(int number) {
    Api.Response response =
        api().get("/_hubstitute/ui/api" + repo + "/issues/" + number + "/runs", owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    List<String> events = new ArrayList<>();
    for (JsonNode run : response.json().get("workflow_runs")) {
      events.add(run.get("event").asString());
    }
    return events;
  }
}
