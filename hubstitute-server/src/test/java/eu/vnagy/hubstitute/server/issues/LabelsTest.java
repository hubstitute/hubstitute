package eu.vnagy.hubstitute.server.issues;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHFileNotFoundException;
import org.kohsuke.github.GHIssue;
import org.kohsuke.github.GHLabel;
import org.kohsuke.github.GHPullRequest;
import org.kohsuke.github.GHRepository;
import tools.jackson.databind.JsonNode;

/** Labels: the repository's, and on issues and pull requests (DESIGN.md §5, "Labels"). */
class LabelsTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String login;
  private String repo;
  private GHRepository repository;

  @BeforeEach
  void setUp() throws Exception {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    repo = "/repos/" + login + "/example-repo";
    assertThat(api().post("/user/repos", json("name", "example-repo"), bearer(owner)).status())
        .isEqualTo(201);
    repository = github(owner.serialize()).getRepository(login + "/example-repo");
  }

  /** New repositories have no labels: GitHub's defaults aren't made. */
  @Test
  void theRepositorysLabels() throws Exception {
    assertThat(repository.listLabels().toList()).isEmpty();

    GHLabel bug = repository.createLabel("bug", "d73a4a", "Something isn't working");
    assertThat(bug.getName()).isEqualTo("bug");
    assertThat(bug.getColor()).isEqualTo("d73a4a");
    assertThat(bug.getDescription()).isEqualTo("Something isn't working");
    assertThat(bug.isDefault()).isFalse();
    assertThat(bug.getUrl()).isEqualTo(baseUrl() + repo + "/labels/bug");
    repository.createLabel("good first issue", "#7057FF");
    repository.createLabel("Docs", "0075ca");

    // Sorted by name; a leading '#' isn't part of a colour, which is lower case.
    assertThat(names(repository.listLabels().toList()))
        .containsExactly("bug", "Docs", "good first issue");
    GHLabel spaced = repository.getLabel("good first issue");
    assertThat(spaced.getColor()).isEqualTo("7057ff");
    // hub4j/github-api sends an empty description.
    assertThat(spaced.getDescription()).isEmpty();
    assertThat(spaced.getUrl()).isEqualTo(baseUrl() + repo + "/labels/good%20first%20issue");
    // Names ignore case.
    assertThat(repository.getLabel("BUG").getId()).isEqualTo(bug.getId());

    GHLabel renamed = bug.set().name("defect");
    assertThat(renamed.getName()).isEqualTo("defect");
    Api.Response patched =
        api()
            .patch(
                repo + "/labels/defect",
                json("color", "000000", "description", "Broken"),
                bearer(owner));
    assertThat(patched.status()).as(patched.body()).isEqualTo(200);
    assertThat(patched.json().get("name").asString()).isEqualTo("defect");
    assertThat(patched.json().get("color").asString()).isEqualTo("000000");
    assertThat(patched.json().get("description").asString()).isEqualTo("Broken");
    assertThat(patched.json().get("id").asLong()).isEqualTo(bug.getId());
    assertThatThrownBy(() -> repository.getLabel("bug"))
        .isInstanceOf(GHFileNotFoundException.class);

    repository.getLabel("Docs").delete();
    assertThat(names(repository.listLabels().toList()))
        .containsExactly("defect", "good first issue");
    assertThat(api().delete(repo + "/labels/Docs", bearer(owner)).status()).isEqualTo(404);
  }

  @Test
  void labelsAreValidatedAndChangedWithPushAccess() {
    assertValidationFailed(
        api().post(repo + "/labels", json("color", "ffffff"), bearer(owner)),
        "Label",
        "name",
        "missing_field");
    assertValidationFailed(
        api().post(repo + "/labels", json("name", "x", "color", "blue"), bearer(owner)),
        "Label",
        "color",
        "invalid");
    assertValidationFailed(
        api().post(repo + "/labels", json("name", " ", "color", "ffffff"), bearer(owner)),
        "Label",
        "name",
        "missing_field");
    assertThat(api().post(repo + "/labels", json("name", "bug"), bearer(owner)).status())
        .isEqualTo(201);
    assertValidationFailed(
        api().post(repo + "/labels", json("name", "BUG", "color", "ffffff"), bearer(owner)),
        "Label",
        "name",
        "already_exists");
    assertThat(api().post(repo + "/labels", json("name", "other"), bearer(owner)).status())
        .isEqualTo(201);
    assertValidationFailed(
        api().patch(repo + "/labels/other", json("new_name", "Bug"), bearer(owner)),
        "Label",
        "name",
        "already_exists");
    assertValidationFailed(
        api().patch(repo + "/labels/other", json("color", "12345"), bearer(owner)),
        "Label",
        "color",
        "invalid");
    assertGitHubError(
        api().post(repo + "/labels", "[]", bearer(owner)), 400, "Problems parsing JSON");
    assertThat(api().patch(repo + "/labels/nope", json("color", "ffffff"), bearer(owner)).status())
        .isEqualTo(404);

    // Readers read; changing takes push access.
    Token stranger = bootstrap.loggedInUser("stranger");
    assertThat(api().get(repo + "/labels/bug", stranger).status()).isEqualTo(200);
    assertThat(api().get(repo + "/labels").json().size()).isEqualTo(2);
    assertGitHubError(
        api().post(repo + "/labels", json("name", "mine"), bearer(stranger)),
        403,
        "Must have push access to Repository.");
    assertThat(api().delete(repo + "/labels/bug", bearer(stranger)).status()).isEqualTo(403);
    assertThat(
            api().patch(repo + "/labels/bug", json("color", "ffffff"), bearer(stranger)).status())
        .isEqualTo(403);
  }

  /**
   * Adding appends, setting replaces, and a label the repository doesn't have is made, with the
   * default colour, as GitHub does.
   */
  @Test
  void labelsOnAnIssue() throws Exception {
    repository.createLabel("bug", "d73a4a");
    GHIssue issue = repository.createIssue("Broken").create();
    String labels = repo + "/issues/" + issue.getNumber() + "/labels";

    assertThat(names(issue.addLabels("bug", "triage"))).containsExactly("bug", "triage");
    GHLabel made = repository.getLabel("triage");
    assertThat(made.getColor()).isEqualTo("ededed");
    assertThat(names(repository.getIssue(issue.getNumber()).getLabels()))
        .containsExactly("bug", "triage");
    // Adding one it has changes nothing; names ignore case.
    assertThat(names(issue.addLabels("BUG"))).containsExactly("bug", "triage");

    // The accepted body shapes.
    Api.Response set = api().put(labels, json("labels", List.of("p1", "bug")), bearer(owner));
    assertThat(set.status()).as(set.body()).isEqualTo(200);
    assertThat(names(set.json())).containsExactly("bug", "p1");
    Api.Response added = api().post(labels, "[\"p2\"]", bearer(owner));
    assertThat(names(added.json())).containsExactly("bug", "p1", "p2");
    Api.Response objects = api().post(labels, "{\"labels\": [{\"name\": \"p3\"}]}", bearer(owner));
    assertThat(names(objects.json())).containsExactly("bug", "p1", "p2", "p3");
    Api.Response one = api().put(labels, "\"bug\"", bearer(owner));
    assertThat(names(one.json())).containsExactly("bug");
    Api.Response listed = api().get(labels, owner);
    assertThat(listed.status()).isEqualTo(200);
    assertThat(names(listed.json())).containsExactly("bug");

    // Removing one answers what's left; one the issue doesn't have is a 404.
    issue.addLabels("p1");
    assertThat(names(issue.removeLabel("bug"))).containsExactly("p1");
    assertGitHubError(api().delete(labels + "/bug", bearer(owner)), 404, "Label does not exist");
    assertThat(api().delete(labels, bearer(owner)).status()).isEqualTo(204);
    assertThat(api().get(labels, owner).json()).isEmpty();
    // Setting none removes all, too.
    issue.addLabels("p1");
    assertThat(api().put(labels, json("labels", List.of()), bearer(owner)).json()).isEmpty();

    // Deleting a label takes it off issues.
    issue.addLabels("p2");
    repository.getLabel("p2").delete();
    assertThat(repository.getIssue(issue.getNumber()).getLabels()).isEmpty();

    assertValidationFailed(
        api().post(labels, json("labels", List.of()), bearer(owner)),
        "Label",
        "labels",
        "missing_field");
    assertGitHubError(api().post(labels, "42", bearer(owner)), 400, "Problems parsing JSON");
    assertThat(api().get(repo + "/issues/99/labels", owner).status()).isEqualTo(404);

    Token stranger = bootstrap.loggedInUser("stranger");
    assertThat(api().get(labels, stranger).status()).isEqualTo(200);
    assertGitHubError(
        api().post(labels, json("labels", List.of("x")), bearer(stranger)),
        403,
        "Must have push access to Repository.");
    assertThat(api().delete(labels, bearer(stranger)).status()).isEqualTo(403);
  }

  /**
   * Labels in an issue's create and update requests: made if missing; from those without push
   * access, silently dropped, as GitHub documents.
   */
  @Test
  void labelsWhenCreatingAndUpdatingIssues() throws Exception {
    Api.Response created =
        api()
            .post(
                repo + "/issues",
                "{\"title\": \"t\", \"labels\": [\"bug\", {\"name\": \"ui\"}]}",
                bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    assertThat(names(created.json().get("labels"))).containsExactly("bug", "ui");
    JsonNode label = created.json().get("labels").get(0);
    assertThat(label.get("url").asString()).isEqualTo(baseUrl() + repo + "/labels/bug");
    assertThat(label.get("color").asString()).isEqualTo("ededed");

    GHIssue issue = repository.getIssue(created.json().get("number").asInt());
    issue.setLabels("ui", "later");
    assertThat(names(repository.getIssue(issue.getNumber()).getLabels()))
        .containsExactly("later", "ui");
    Api.Response cleared =
        api()
            .patch(repo + "/issues/" + issue.getNumber(), json("labels", List.of()), bearer(owner));
    assertThat(cleared.json().get("labels")).isEmpty();
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "t", "labels", List.of(1)), bearer(owner)),
        "Issue",
        "labels",
        "invalid");

    Token stranger = bootstrap.loggedInUser("stranger");
    Api.Response theirs =
        api()
            .post(
                repo + "/issues",
                json("title", "theirs", "labels", List.of("bug", "new")),
                bearer(stranger));
    assertThat(theirs.status()).isEqualTo(201);
    assertThat(theirs.json().get("labels")).isEmpty();
    assertThat(api().get(repo + "/labels/new", owner).status()).isEqualTo(404);
  }

  /** {@code labels=a,b}: issues with all of them, names ignoring case. */
  @Test
  void listingIssuesByLabel() throws Exception {
    GHIssue both = repository.createIssue("both").create();
    both.addLabels("bug", "ui");
    GHIssue bug = repository.createIssue("bug").create();
    bug.addLabels("bug");
    repository.createIssue("none").create();

    assertThat(titles("?labels=bug")).containsExactly("bug", "both");
    assertThat(titles("?labels=BUG,ui")).containsExactly("both");
    assertThat(titles("?labels=bug,nope")).isEmpty();
    assertThat(titles("?labels=")).containsExactly("none", "bug", "both");
  }

  @Test
  void labelsOnAPullRequest() throws Exception {
    String pat = bootstrap.tokenFor(login, "repo");
    String url = baseUrl() + "/" + login + "/example-repo.git";
    try (LocalGit local = LocalGit.init()) {
      local.commit("README.md", "# Example\n", "Initial commit");
      local.push(url, token(pat), "+refs/heads/main:refs/heads/main");
      local.checkoutNewBranch("feature");
      local.commit("feature.txt", "feature\n", "A feature");
      local.push(url, token(pat), "+refs/heads/feature:refs/heads/feature");
    }
    GHPullRequest pr = repository.createPullRequest("A feature", "feature", "main", null);

    pr.addLabels("enhancement");
    GHPullRequest read = repository.getPullRequest(pr.getNumber());
    assertThat(names(read.getLabels())).containsExactly("enhancement");
    api().post(repo + "/labels", json("name", "plain"), bearer(owner));
    pr.addLabels("plain");
    Api.Response listed = api().get(repo + "/pulls", owner);
    assertThat(names(listed.json().get(0).get("labels"))).containsExactly("enhancement", "plain");
    // pulls/list's labels have a description, a string: empty without one.
    assertThat(listed.json().get(0).get("labels").get(1).get("description").asString()).isEmpty();
    assertThat(names(repository.getIssue(pr.getNumber()).getLabels()))
        .containsExactly("enhancement", "plain");
    pr.removeLabel("enhancement");
    assertThat(names(repository.getPullRequest(pr.getNumber()).getLabels()))
        .containsExactly("plain");
  }

  private List<String> titles(String query) {
    Api.Response response = api().get(repo + "/issues" + query, owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    List<String> titles = new ArrayList<>();
    response.json().forEach(issue -> titles.add(issue.get("title").asString()));
    return titles;
  }

  private static List<String> names(java.util.Collection<GHLabel> labels) {
    return labels.stream().map(GHLabel::getName).toList();
  }

  private static List<String> names(JsonNode labels) {
    List<String> names = new ArrayList<>();
    labels.forEach(label -> names.add(label.get("name").asString()));
    return names;
  }
}
