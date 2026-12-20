package eu.vnagy.hubstitute.server.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The URLs the log and release-asset downloads redirect to (DESIGN.md §9, "Web UI"). They carry
 * their own credential, so any web page may read them: the web UI can run on another origin than
 * hubstitute's external URL, and fetch follows its redirects there.
 */
public final class SignedUrls {

  private SignedUrls() {}

  /** {@code path} answers cross-origin reads, and their preflights, for any origin. */
  public static void assertReadableFromAnyOrigin(Api api, String path) {
    // After a redirect to another origin, the browser sends "null".
    for (String origin : new String[] {"null", "http://ui.example.test"}) {
      Api.Response read = api.get(path, "Origin", origin);
      assertThat(read.header("Access-Control-Allow-Origin")).as(origin).isEqualTo("*");
      assertThat(read.header("Access-Control-Allow-Credentials")).as(origin).isNull();
    }

    Api.Response preflight =
        api.send(
            "OPTIONS",
            path,
            null,
            new String[] {
              "Origin", "http://ui.example.test",
              "Access-Control-Request-Method", "GET",
              "Access-Control-Request-Headers", "authorization"
            });
    assertThat(preflight.status()).isEqualTo(200);
    assertThat(preflight.header("Access-Control-Allow-Origin")).isEqualTo("*");
    assertThat(preflight.header("Access-Control-Allow-Methods")).contains("GET");
    assertThat(preflight.header("Access-Control-Allow-Headers"))
        .containsIgnoringCase("authorization");

    // The API itself stays same-origin only.
    assertThat(
            api.get("/user", "Origin", "http://ui.example.test")
                .header("Access-Control-Allow-Origin"))
        .isNull();
  }
}
