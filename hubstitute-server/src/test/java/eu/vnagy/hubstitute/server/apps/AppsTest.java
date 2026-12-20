package eu.vnagy.hubstitute.server.apps;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.spec.RSAPrivateCrtKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.bouncycastle.asn1.pkcs.RSAPrivateKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import tools.jackson.databind.JsonNode;

/**
 * GitHub Apps (DESIGN.md §5, "GitHub Apps"): registered and installed over the admin API, they
 * authenticate with JWTs they sign, and mint installation tokens that act as their bot.
 */
class AppsTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String org;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    org = bootstrap.organization("octo-org", bootstrap.login(owner));
    for (String name : List.of("one", "two", "three")) {
      Api.Response created =
          api().post("/orgs/" + org + "/repos", json("name", name, "private", true), bearer(owner));
      assertThat(created.status()).as(created.body()).isEqualTo(201);
    }
  }

  @Test
  void anInstallationTokenWritesToItsRepositoriesOnlyAsTheAppsBot() throws Exception {
    JsonNode app = register("Deploy Bot", Map.of("contents", "write", "issues", "write"));
    long appId = app.get("id").asLong();
    String slug = app.get("slug").asString();
    assertThat(slug).isEqualTo("deploy-bot");
    assertThat(app.get("client_id").asString()).startsWith("Iv");
    assertThat(app.get("pem").asString()).startsWith("-----BEGIN RSA PRIVATE KEY-----");
    PrivateKey key = pkcs1(app.get("pem").asString());
    long installation = install(slug, "selected", List.of("one", "two"));
    String jwt = jwt(String.valueOf(appId), key, Instant.now().minusSeconds(30), 600);

    // As the app.
    Api.Response self = api().get("/app", auth(jwt));
    assertThat(self.status()).as(self.body()).isEqualTo(200);
    assertThat(self.json().get("id").asLong()).isEqualTo(appId);
    assertThat(self.json().get("slug").asString()).isEqualTo(slug);
    assertThat(self.json().get("name").asString()).isEqualTo("Deploy Bot");
    assertThat(self.json().get("owner").get("login").asString()).isEqualTo(org);
    assertThat(self.json().get("permissions").get("issues").asString()).isEqualTo("write");
    assertThat(self.json().get("installations_count").asInt()).isEqualTo(1);
    Api.Response installations = api().get("/app/installations", auth(jwt));
    assertThat(installations.json()).hasSize(1);
    JsonNode found = installations.json().get(0);
    assertThat(found.get("id").asLong()).isEqualTo(installation);
    assertThat(found.get("app_id").asLong()).isEqualTo(appId);
    assertThat(found.get("app_slug").asString()).isEqualTo(slug);
    assertThat(found.get("account").get("login").asString()).isEqualTo(org);
    assertThat(found.get("target_type").asString()).isEqualTo("Organization");
    assertThat(found.get("repository_selection").asString()).isEqualTo("selected");
    for (String path :
        List.of(
            "/app/installations/" + installation,
            "/orgs/" + org + "/installation",
            "/users/" + org + "/installation",
            "/repos/" + org + "/one/installation")) {
      Api.Response response = api().get(path, auth(jwt));
      assertThat(response.status()).as(path + ": " + response.body()).isEqualTo(200);
      assertThat(response.json().get("id").asLong()).isEqualTo(installation);
    }
    // A repository the installation doesn't cover, and an account without one.
    assertThat(api().get("/repos/" + org + "/three/installation", auth(jwt)).status())
        .isEqualTo(404);
    assertThat(api().get("/users/" + bootstrap.login(owner) + "/installation", auth(jwt)).status())
        .isEqualTo(404);
    assertThat(api().get("/app/installations/999999", auth(jwt)).status()).isEqualTo(404);

    // A token narrowed to one repository, with read access to issues.
    Api.Response minted =
        api()
            .post(
                "/app/installations/" + installation + "/access_tokens",
                "{\"repositories\": [\"one\"], \"permissions\": {\"contents\": \"write\"}}",
                auth(jwt));
    assertThat(minted.status()).as(minted.body()).isEqualTo(201);
    String token = minted.json().get("token").asString();
    assertThat(token).startsWith("ghs_");
    assertThat(OffsetDateTime.parse(minted.json().get("expires_at").asString()).toInstant())
        .isCloseTo(Instant.now().plus(Duration.ofHours(1)), within(Duration.ofMinutes(1)));
    assertThat(minted.json().get("repository_selection").asString()).isEqualTo("selected");
    // An installation has no repositories or organisations of its own.
    for (String path : List.of("/user/repos", "/user/orgs")) {
      Api.Response mine = api().get(path, auth(token));
      assertThat(mine.status()).as(path).isEqualTo(403);
      assertThat(mine.json().get("message").asString())
          .isEqualTo("Resource not accessible by integration");
    }
    assertThat(minted.json().get("permissions").get("contents").asString()).isEqualTo("write");
    assertThat(names(minted.json().get("repositories"))).containsExactly("one");

    // It writes there, as the bot; elsewhere it sees nothing.
    Api.Response issue =
        api().post("/repos/" + org + "/one/issues", json("title", "From the app"), auth(token));
    assertThat(issue.status()).as(issue.body()).isEqualTo(201);
    assertThat(issue.json().get("user").get("login").asString()).isEqualTo(slug + "[bot]");
    assertThat(issue.json().get("user").get("type").asString()).isEqualTo("Bot");
    assertThat(api().post("/repos/" + org + "/one/labels", json("name", "x"), auth(token)).status())
        .isEqualTo(201);
    assertThat(
            api().post("/repos/" + org + "/two/issues", json("title", "No"), auth(token)).status())
        .isEqualTo(404);
    assertThat(api().get("/repos/" + org + "/three", auth(token)).status()).isEqualTo(404);
    Api.Response repositories = api().get("/installation/repositories", auth(token));
    assertThat(repositories.status()).as(repositories.body()).isEqualTo(200);
    assertThat(repositories.json().get("total_count").asInt()).isEqualTo(1);
    assertThat(names(repositories.json().get("repositories"))).containsExactly("one");

    // Without narrowing: the installation's repositories and permissions.
    Api.Response wide =
        api().post("/app/installations/" + installation + "/access_tokens", "", auth(jwt));
    assertThat(wide.status()).as(wide.body()).isEqualTo(201);
    assertThat(names(wide.json().get("repositories"))).containsExactlyInAnyOrder("one", "two");
    assertThat(wide.json().get("permissions").get("issues").asString()).isEqualTo("write");
    String wideToken = wide.json().get("token").asString();
    assertThat(
            api()
                .post("/repos/" + org + "/two/issues", json("title", "Yes"), auth(wideToken))
                .status())
        .isEqualTo(201);

    // Revoked, it's gone.
    assertThat(api().delete("/installation/token", auth(token)).status()).isEqualTo(204);
    assertGitHubError(api().get("/installation/repositories", auth(token)), 401, "Bad credentials");
  }

  /**
   * Unlike a workflow's {@code GITHUB_TOKEN}, an installation token's events trigger workflows, as
   * on GitHub. Main suite only: runs stay queued.
   */
  @Test
  @DisabledIf(
      value = eu.vnagy.hubstitute.server.actions.act.ActTest.ENABLED,
      disabledReason = "runs stay queued only without an executor")
  void theBotsEventsTriggerWorkflows() throws Exception {
    try (LocalGit local = LocalGit.init()) {
      local.commit(
          ".github/workflows/triage.yml",
          "name: Triage\non: issues\njobs:\n  t:\n    runs-on: ubuntu-latest\n    steps: []\n",
          "Triage");
      local.push(
          baseUrl() + "/" + org + "/one.git",
          LocalGit.token(bootstrap.tokenFor(bootstrap.login(owner), "repo")),
          "+refs/heads/main:refs/heads/main");
    }
    JsonNode app = register("Triager", Map.of("issues", "write"));
    long installation = install(app.get("slug").asString(), "selected", List.of("one"));
    String jwt =
        jwt(app.get("id").asString(), pkcs1(app.get("pem").asString()), Instant.now(), 300);
    String token =
        api()
            .post("/app/installations/" + installation + "/access_tokens", "{}", auth(jwt))
            .json()
            .get("token")
            .asString();

    assertThat(
            api().post("/repos/" + org + "/one/issues", json("title", "Bot"), auth(token)).status())
        .isEqualTo(201);

    JsonNode runs = api().get("/repos/" + org + "/one/actions/runs", owner).json();
    assertThat(runs.get("total_count").asInt()).isEqualTo(1);
    assertThat(runs.get("workflow_runs").get(0).get("actor").get("login").asString())
        .isEqualTo("triager[bot]");
  }

  /** Narrowing can't widen: repositories and permissions the installation hasn't are a 422. */
  @Test
  void tokensCanOnlyBeNarrowed() throws Exception {
    JsonNode app = register("Narrow", Map.of("issues", "read"));
    long installation = install(app.get("slug").asString(), "selected", List.of("one"));
    String jwt =
        jwt(app.get("id").asString(), pkcs1(app.get("pem").asString()), Instant.now(), 300);
    String tokens = "/app/installations/" + installation + "/access_tokens";

    assertThat(api().post(tokens, json("repositories", List.of("two")), auth(jwt)).status())
        .isEqualTo(422);
    assertThat(api().post(tokens, json("repositories", List.of("nope")), auth(jwt)).status())
        .isEqualTo(422);
    assertThat(api().post(tokens, "{\"permissions\": {\"issues\": \"write\"}}", auth(jwt)).status())
        .isEqualTo(422);
    assertThat(
            api().post(tokens, "{\"permissions\": {\"contents\": \"read\"}}", auth(jwt)).status())
        .isEqualTo(422);
    long one = api().get("/repos/" + org + "/one", owner).json().get("id").asLong();
    Api.Response byId = api().post(tokens, json("repository_ids", List.of(one)), auth(jwt));
    assertThat(byId.status()).as(byId.body()).isEqualTo(201);
    // Read access to issues: it reads, it doesn't write.
    String token = byId.json().get("token").asString();
    assertThat(api().get("/repos/" + org + "/one/issues", auth(token)).status()).isEqualTo(200);
    assertGitHubError(
        api().post("/repos/" + org + "/one/labels", json("name", "x"), auth(token)),
        403,
        "Must have push access to Repository.");
  }

  /**
   * An app's JWT: signed with its key, issued by its ID or client ID, valid for at most ten
   * minutes. Anything else is {@code 401}, and so is calling the app endpoints without one.
   */
  @Test
  void appJwts() throws Exception {
    KeyPair keys = KeyPairGenerator.getInstance("RSA").generateKeyPair();
    Api.Response registered =
        api()
            .post(
                "/_hubstitute/apps",
                json(
                    "name",
                    "Own Key",
                    "owner",
                    org,
                    "public_key",
                    "-----BEGIN PUBLIC KEY-----\n"
                        + Base64.getMimeEncoder().encodeToString(keys.getPublic().getEncoded())
                        + "\n-----END PUBLIC KEY-----\n"),
                bearer(bootstrap.admin()));
    assertThat(registered.status()).as(registered.body()).isEqualTo(201);
    assertThat(registered.json().has("pem")).isFalse();
    String id = registered.json().get("id").asString();
    String clientId = registered.json().get("client_id").asString();
    PrivateKey key = keys.getPrivate();
    Instant now = Instant.now();

    assertThat(api().get("/app", auth(jwt(id, key, now, 600))).status()).isEqualTo(200);
    assertThat(api().get("/app", auth(jwt(clientId, key, now, 60))).status()).isEqualTo(200);
    PrivateKey other = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPrivate();
    assertGitHubError(api().get("/app", auth(jwt(id, other, now, 60))), 401, "Bad credentials");
    assertGitHubError(
        api().get("/app", auth(jwt(id, key, now.minusSeconds(700), 600))), 401, "Bad credentials");
    assertGitHubError(api().get("/app", auth(jwt(id, key, now, 1200))), 401, "Bad credentials");
    // An issuer that's no app goes to the identity provider, which refuses it.
    assertGitHubError(api().get("/app", auth(jwt("424242", key, now, 60))), 401, "Bad credentials");
    // Not an app: no app endpoints. As an app: no user endpoints.
    assertGitHubError(api().get("/app", owner), 401, "A JSON web token could not be decoded");
    assertGitHubError(
        api().get("/app/installations"), 401, "A JSON web token could not be decoded");
    assertThat(api().get("/repos/" + org + "/one", auth(jwt(id, key, now, 60))).status())
        .isEqualTo(404);
    // And an installation token is no app either.
    assertThat(api().get("/installation/repositories", owner).status()).isEqualTo(403);
  }

  @Test
  void theAdminApiRegistersAndInstalls() {
    Token admin = bootstrap.admin();
    assertGitHubError(
        api().post("/_hubstitute/apps", json("name", "x", "owner", org), bearer(owner)),
        403,
        "Must be a site administrator");
    assertThat(api().post("/_hubstitute/apps", json("owner", org), bearer(admin)).status())
        .isEqualTo(422);
    assertThat(
            api()
                .post("/_hubstitute/apps", json("name", "x", "owner", "nobody-here"), bearer(admin))
                .status())
        .isEqualTo(422);
    assertThat(
            api()
                .post(
                    "/_hubstitute/apps",
                    json("name", "x", "owner", org, "permissions", Map.of("issues", "all")),
                    bearer(admin))
                .status())
        .isEqualTo(422);
    assertThat(
            api()
                .post(
                    "/_hubstitute/apps",
                    json("name", "x", "owner", org, "public_key", "not a key"),
                    bearer(admin))
                .status())
        .isEqualTo(422);
    JsonNode app = register("Twice", Map.of());
    assertThat(
            api()
                .post("/_hubstitute/apps", json("name", "Twice", "owner", org), bearer(admin))
                .status())
        .isEqualTo(422);
    String installations = "/_hubstitute/apps/" + app.get("slug").asString() + "/installations";
    assertThat(api().post(installations, json("account", "nobody-here"), bearer(admin)).status())
        .isEqualTo(422);
    assertThat(
            api()
                .post(
                    installations,
                    json(
                        "account",
                        org,
                        "repository_selection",
                        "selected",
                        "repositories",
                        List.of("nope")),
                    bearer(admin))
                .status())
        .isEqualTo(422);
    assertThat(
            api()
                .post("/_hubstitute/apps/nope/installations", json("account", org), bearer(admin))
                .status())
        .isEqualTo(404);
    Api.Response all = api().post(installations, json("account", org), bearer(admin));
    assertThat(all.status()).as(all.body()).isEqualTo(201);
    assertThat(all.json().get("repository_selection").asString()).isEqualTo("all");
    assertThat(api().post(installations, json("account", org), bearer(admin)).status())
        .isEqualTo(422);
  }

  private JsonNode register(String name, Map<String, String> permissions) {
    Api.Response response =
        api()
            .post(
                "/_hubstitute/apps",
                json("name", name, "owner", org, "permissions", permissions),
                bearer(bootstrap.admin()));
    assertThat(response.status()).as(response.body()).isEqualTo(201);
    return response.json();
  }

  private long install(String slug, String selection, List<String> repositories) {
    Api.Response response =
        api()
            .post(
                "/_hubstitute/apps/" + slug + "/installations",
                json(
                    "account",
                    org,
                    "repository_selection",
                    selection,
                    "repositories",
                    repositories),
                bearer(bootstrap.admin()));
    assertThat(response.status()).as(response.body()).isEqualTo(201);
    return response.json().get("id").asLong();
  }

  /** An app's JWT, as GitHub documents it: RS256, {@code iss}, {@code iat}, {@code exp}. */
  static String jwt(String issuer, PrivateKey key, Instant issuedAt, long seconds)
      throws Exception {
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(),
            new JWTClaimsSet.Builder()
                .issuer(issuer)
                .issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(issuedAt.plusSeconds(seconds)))
                .build());
    jwt.sign(new RSASSASigner(key));
    return jwt.serialize();
  }

  /** A PKCS#1 PEM private key, as GitHub hands them out. */
  static PrivateKey pkcs1(String pem) throws Exception {
    String base64 = pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
    RSAPrivateKey key = RSAPrivateKey.getInstance(Base64.getDecoder().decode(base64));
    return KeyFactory.getInstance("RSA")
        .generatePrivate(
            new RSAPrivateCrtKeySpec(
                key.getModulus(),
                key.getPublicExponent(),
                key.getPrivateExponent(),
                key.getPrime1(),
                key.getPrime2(),
                key.getExponent1(),
                key.getExponent2(),
                key.getCoefficient()));
  }

  /** {@code Authorization: Bearer}, for an app's JWT or an installation token. */
  private static String[] auth(String credential) {
    return new String[] {"Authorization", "Bearer " + credential};
  }

  private static List<String> names(JsonNode repositories) {
    List<String> names = new ArrayList<>();
    repositories.forEach(repository -> names.add(repository.get("name").asString()));
    return names;
  }
}
