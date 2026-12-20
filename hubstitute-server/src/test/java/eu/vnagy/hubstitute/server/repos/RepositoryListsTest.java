package eu.vnagy.hubstitute.server.repos;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHOrganization;
import org.kohsuke.github.GHRepository;
import tools.jackson.databind.JsonNode;

/**
 * Listing repositories and organisations: {@code GET /user/repos}, {@code GET /user/orgs} and
 * {@code GET /orgs/{org}/repos}. hubstitute has no outside collaborators, so a user's repositories
 * are their own and their organisations'.
 */
class RepositoryListsTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token alice;
  private Token bob;
  private String aliceLogin;
  private String org;
  private String otherOrg;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    alice = bootstrap.loggedInUser("alice");
    bob = bootstrap.loggedInUser("bob");
    aliceLogin = bootstrap.login(alice);
    org = bootstrap.organization("octo-org", bootstrap.login(bob));
    bootstrap.addMember(org, aliceLogin, "member");
    otherOrg = bootstrap.organization("other-org", bootstrap.login(bob));

    create("/user/repos", alice, "b-repo", false);
    create("/user/repos", alice, "a-private", true);
    create("/user/repos", bob, "bobs-repo", false);
    create("/orgs/" + org + "/repos", bob, "org-public", false);
    create("/orgs/" + org + "/repos", bob, "org-private", true);
    create("/orgs/" + otherOrg + "/repos", bob, "elsewhere", false);
  }

  private void create(String path, Token token, String name, boolean isPrivate) {
    Api.Response created =
        api().post(path, json("name", name, "private", isPrivate), bearer(token));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
  }

  private List<String> names(String path, Token token) {
    Api.Response response = token == null ? api().get(path) : api().get(path, token);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    List<String> names = new ArrayList<>();
    response.json().forEach(repo -> names.add(repo.get("full_name").asString()));
    return names;
  }

  @Test
  void aUsersRepositoriesAreTheirOwnAndTheirOrganisations() throws IOException {
    String own = aliceLogin + "/";
    String member = org + "/";
    List<String> all =
        List.of(member + "org-private", member + "org-public", own + "a-private", own + "b-repo");
    // By full name, by default.
    assertThat(names("/user/repos", alice)).containsExactlyElementsOf(sorted(all));
    assertThat(names("/user/repos?direction=desc", alice))
        .containsExactlyElementsOf(sorted(all).reversed());

    assertThat(names("/user/repos?visibility=private", alice))
        .containsExactlyElementsOf(sorted(List.of(member + "org-private", own + "a-private")));
    assertThat(names("/user/repos?visibility=public", alice))
        .containsExactlyElementsOf(sorted(List.of(member + "org-public", own + "b-repo")));
    assertThat(names("/user/repos?affiliation=owner", alice))
        .containsExactly(own + "a-private", own + "b-repo");
    assertThat(names("/user/repos?affiliation=organization_member", alice))
        .containsExactly(member + "org-private", member + "org-public");
    assertThat(names("/user/repos?affiliation=collaborator", alice)).isEmpty();
    assertThat(names("/user/repos?affiliation=owner,collaborator&visibility=private", alice))
        .containsExactly(own + "a-private");
    assertThat(names("/user/repos?type=owner", alice))
        .containsExactly(own + "a-private", own + "b-repo");
    assertThat(names("/user/repos?type=member", alice))
        .containsExactly(member + "org-private", member + "org-public");
    assertThat(names("/user/repos?type=public", alice))
        .containsExactlyElementsOf(sorted(List.of(member + "org-public", own + "b-repo")));
    assertThat(names("/user/repos?type=private", alice))
        .containsExactlyElementsOf(sorted(List.of(member + "org-private", own + "a-private")));

    // Newest first, by default, for the other orders: the setup created them in this order.
    assertThat(names("/user/repos?sort=created", alice))
        .containsExactly(
            member + "org-private", member + "org-public", own + "a-private", own + "b-repo");
    assertThat(names("/user/repos?sort=updated&direction=asc", alice))
        .containsExactly(
            own + "b-repo", own + "a-private", member + "org-public", member + "org-private");
    assertThat(names("/user/repos?sort=pushed", alice)).hasSize(4);
    assertThat(names("/user/repos?since=2999-01-01T00:00:00Z", alice)).isEmpty();
    assertThat(names("/user/repos?before=2999-01-01T00:00:00Z", alice)).hasSize(4);
    assertThat(names("/user/repos?before=2000-01-01T00:00:00Z", alice)).isEmpty();

    Api.Response page = api().get("/user/repos?per_page=3", alice);
    assertThat(page.json().size()).isEqualTo(3);
    assertThat(page.header("Link")).contains("rel=\"next\"");

    // The full representation, with the caller's permissions.
    JsonNode first = api().get("/user/repos?affiliation=owner", alice).json().get(0);
    assertThat(first.get("permissions").get("admin").asBoolean()).isTrue();
    assertThat(first.get("private").asBoolean()).isTrue();
    JsonNode orgRepo = api().get("/user/repos?type=member", alice).json().get(0);
    assertThat(orgRepo.get("permissions").get("admin").asBoolean()).isFalse();
    assertThat(orgRepo.get("permissions").get("push").asBoolean()).isTrue();

    // A real client.
    List<String> listed = new ArrayList<>();
    for (GHRepository repo : github(alice.serialize()).getMyself().listRepositories()) {
      listed.add(repo.getFullName());
    }
    assertThat(listed).containsExactlyInAnyOrderElementsOf(all);
  }

  @Test
  void listingRepositoriesValidatesItsParameters() {
    for (String query :
        List.of(
            "visibility=secret",
            "affiliation=friend",
            "type=forks",
            "sort=stars",
            "direction=up",
            "since=yesterday",
            "type=owner&visibility=private",
            "type=owner&affiliation=owner")) {
      Api.Response response = api().get("/user/repos?" + query, alice);
      assertThat(response.status()).as(query + ": " + response.body()).isEqualTo(422);
    }
    assertThat(api().get("/user/repos").status()).isEqualTo(401);
  }

  @Test
  void aSiteAdminListsTheirOwnRepositoriesOnly() {
    assertThat(names("/user/repos", bootstrap.admin())).isEmpty();
  }

  @Test
  void aUsersOrganisations() throws IOException {
    Api.Response orgs = api().get("/user/orgs", alice);
    assertThat(orgs.status()).isEqualTo(200);
    assertThat(orgs.json().size()).isEqualTo(1);
    assertThat(orgs.json().get(0).get("login").asString()).isEqualTo(org);
    assertThat(orgs.json().get(0).get("repos_url").asString()).endsWith("/orgs/" + org + "/repos");

    List<String> bobs = new ArrayList<>();
    api().get("/user/orgs", bob).json().forEach(o -> bobs.add(o.get("login").asString()));
    assertThat(bobs).containsExactly(org, otherOrg);
    Api.Response page = api().get("/user/orgs?per_page=1", bob);
    assertThat(page.json().size()).isEqualTo(1);
    assertThat(page.header("Link")).contains("rel=\"next\"");

    assertThat(api().get("/user/orgs", bootstrap.loggedInUser("loner")).json().size()).isZero();
    assertThat(api().get("/user/orgs").status()).isEqualTo(401);

    List<String> listed = new ArrayList<>();
    for (GHOrganization o : github(bob.serialize()).getMyself().getAllOrganizations()) {
      listed.add(o.getLogin());
    }
    assertThat(listed).containsExactlyInAnyOrder(org, otherOrg);
  }

  @Test
  void anOrganisationsRepositoriesAreThoseTheCallerCanSee() throws IOException {
    String repos = "/orgs/" + org + "/repos";
    // Newest first, by default.
    assertThat(names(repos, alice)).containsExactly(org + "/org-private", org + "/org-public");
    assertThat(names(repos + "?sort=full_name", alice))
        .containsExactly(org + "/org-private", org + "/org-public");
    assertThat(names(repos + "?sort=created&direction=asc", alice))
        .containsExactly(org + "/org-public", org + "/org-private");
    assertThat(names(repos + "?type=private", alice)).containsExactly(org + "/org-private");
    assertThat(names(repos + "?type=public", alice)).containsExactly(org + "/org-public");
    assertThat(names(repos + "?type=member", alice)).hasSize(2);
    assertThat(names(repos + "?type=sources", alice)).hasSize(2);
    assertThat(names(repos + "?type=forks", alice)).isEmpty();
    assertThat(names(repos + "?sort=updated", alice)).hasSize(2);
    assertThat(names(repos + "?sort=pushed", alice)).hasSize(2);

    // Others see the public ones.
    Token stranger = bootstrap.loggedInUser("stranger");
    assertThat(names(repos, stranger)).containsExactly(org + "/org-public");
    assertThat(names(repos + "?type=private", stranger)).isEmpty();
    assertThat(names(repos + "?type=member", stranger)).isEmpty();
    assertThat(names(repos, null)).containsExactly(org + "/org-public");

    JsonNode minimal = api().get(repos + "?type=public", alice).json().get(0);
    assertThat(minimal.get("owner").get("login").asString()).isEqualTo(org);
    assertThat(minimal.get("permissions").get("push").asBoolean()).isTrue();

    assertThat(api().get(repos + "?type=everything", alice).status()).isEqualTo(422);
    assertThat(api().get(repos + "?sort=stars", alice).status()).isEqualTo(422);
    assertThat(api().get("/orgs/no-such-org/repos", alice).status()).isEqualTo(404);
    assertThat(api().get("/orgs/" + aliceLogin + "/repos", alice).status()).isEqualTo(404);

    List<String> listed = new ArrayList<>();
    for (GHRepository repo : github(alice.serialize()).getOrganization(org).listRepositories()) {
      listed.add(repo.getName());
    }
    assertThat(listed).containsExactlyInAnyOrder("org-private", "org-public");
  }

  private static List<String> sorted(List<String> names) {
    return names.stream().sorted().toList();
  }
}
