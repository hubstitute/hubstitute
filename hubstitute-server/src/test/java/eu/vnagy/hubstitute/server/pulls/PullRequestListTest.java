package eu.vnagy.hubstitute.server.pulls;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@code GET …/pulls}: filters, sorting and pagination. */
class PullRequestListTest extends PullRequestTestSupport {

  @BeforeEach
  void threePullRequests() throws Exception {
    branch("one", "1.txt", "1\n", "One");
    local.checkout("main");
    branch("two", "2.txt", "2\n", "Two");
    local.checkout("main");
    branch("three", "3.txt", "3\n", "Three");
    open("one");
    open("two");
    assertThat(create("three", "two", "title", "three").status()).isEqualTo(201);
    api().patch(repo + "/pulls/1", json("state", "closed"), bearer(owner));
    api().post(repo + "/issues/2/comments", json("body", "Hi"), bearer(owner));
    api().post(repo + "/issues/2/comments", json("body", "Again"), bearer(owner));
  }

  @Test
  void theSimpleRepresentation() {
    Api.Response response = api().get(repo + "/pulls?state=all&direction=asc", owner);

    assertThat(response.status()).isEqualTo(200);
    var first = response.json().get(0);
    assertThat(first.get("title").asString()).isEqualTo("one");
    assertThat(first.get("state").asString()).isEqualTo("closed");
    assertThat(first.get("head").get("ref").asString()).isEqualTo("one");
    assertThat(first.has("mergeable")).isFalse();
    assertThat(first.has("commits")).isFalse();
  }

  @Test
  void states() {
    assertThat(titles("")).containsExactly("three", "two");
    assertThat(titles("?state=open")).containsExactly("three", "two");
    assertThat(titles("?state=closed")).containsExactly("one");
    assertThat(titles("?state=all")).containsExactly("three", "two", "one");
  }

  @Test
  void headAndBase() {
    assertThat(titles("?state=all&head=" + login + ":two")).containsExactly("two");
    assertThat(titles("?state=all&head=two")).containsExactly("two");
    assertThat(titles("?state=all&head=someone:two")).isEmpty();
    assertThat(titles("?state=all&base=two")).containsExactly("three");
    assertThat(titles("?state=all&base=main")).containsExactly("two", "one");
  }

  /**
   * {@code direction} defaults to {@code desc} for {@code created}, {@code asc} otherwise. {@code
   * popularity} is the comment count. {@code long-running} counts those open for a month that
   * changed in the last month: none, for pull requests opened just now.
   */
  @Test
  void sorting() {
    assertThat(titles("?state=all&sort=created&direction=asc"))
        .containsExactly("one", "two", "three");
    assertThat(titles("?state=all&sort=updated")).containsExactly("three", "one", "two");
    assertThat(titles("?state=all&sort=updated&direction=desc"))
        .containsExactly("two", "one", "three");
    assertThat(titles("?state=all&sort=popularity")).containsExactly("one", "three", "two");
    assertThat(titles("?state=all&sort=long-running")).isEmpty();
  }

  @Test
  void invalidParameters() {
    assertValidationFailed(
        api().get(repo + "/pulls?state=merged", owner), "PullRequest", "state", "invalid");
    assertValidationFailed(
        api().get(repo + "/pulls?sort=size", owner), "PullRequest", "sort", "invalid");
    assertValidationFailed(
        api().get(repo + "/pulls?direction=up", owner), "PullRequest", "direction", "invalid");
  }

  @Test
  void pagination() {
    Api.Response page = api().get(repo + "/pulls?state=all&per_page=2", owner);

    assertThat(page.json()).hasSize(2);
    assertThat(page.header("Link")).contains("rel=\"next\"");
    assertThat(titles("?state=all&per_page=2&page=2")).containsExactly("one");
  }

  private List<String> titles(String query) {
    Api.Response response = api().get(repo + "/pulls" + query, owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().valueStream().map(p -> p.get("title").asString()).toList();
  }
}
