package eu.vnagy.hubstitute.server.ui;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Users of the Keycloak realm, created through Keycloak's admin API: every test gets its own, so
 * tests never see each other's data.
 */
final class KeycloakUsers {

  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** A user of the realm, who logs in with a password. */
  record User(String username, String password) {

    /** An access token, as a script gets one (the demo realm's password grant client). */
    String accessToken() {
      return token(
          "/realms/" + UiEnvironment.REALM,
          Map.of(
              "grant_type", "password",
              "client_id", "hubstitute-cli",
              "username", username,
              "password", password,
              "scope", "openid"));
    }
  }

  private KeycloakUsers() {}

  /** A new user; a site admin of hubstitute if {@code admin}. */
  static User create(String prefix, boolean admin) {
    String username = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    String password = "pw-" + UUID.randomUUID();
    String users = "/admin/realms/" + UiEnvironment.REALM + "/users";
    HttpResponse<String> created =
        admin(
            "POST",
            users,
            JSON.writeValueAsString(
                Map.of(
                    "username",
                    username,
                    "email",
                    username + "@example.com",
                    "emailVerified",
                    true,
                    "firstName",
                    prefix,
                    "lastName",
                    "Example",
                    "enabled",
                    true,
                    "credentials",
                    List.of(Map.of("type", "password", "value", password, "temporary", false)))));
    check(created, 201);
    if (admin) {
      String location = created.headers().firstValue("Location").orElseThrow();
      String id = location.substring(location.lastIndexOf('/') + 1);
      HttpResponse<String> role =
          admin("GET", "/admin/realms/" + UiEnvironment.REALM + "/roles/hubstitute-admin", null);
      check(role, 200);
      check(admin("POST", users + "/" + id + "/role-mappings/realm", "[" + role.body() + "]"), 204);
    }
    return new User(username, password);
  }

  private static HttpResponse<String> admin(String method, String path, String body) {
    String token =
        token(
            "/realms/master",
            Map.of(
                "grant_type", "password",
                "client_id", "admin-cli",
                "username", "admin",
                "password", "admin"));
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(UiEnvironment.keycloakUrl() + path))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    return send(request.build());
  }

  private static String token(String realm, Map<String, String> form) {
    String encoded =
        form.entrySet().stream()
            .map(e ->
                URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)
                    + "="
                    + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
    HttpResponse<String> response =
        send(
            HttpRequest.newBuilder(
                    URI.create(
                        UiEnvironment.keycloakUrl() + realm + "/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encoded))
                .build());
    check(response, 200);
    JsonNode json = JSON.readTree(response.body());
    return json.get("access_token").asString();
  }

  private static HttpResponse<String> send(HttpRequest request) {
    try {
      return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static void check(HttpResponse<String> response, int status) {
    if (response.statusCode() != status) {
      throw new IllegalStateException(
          response.request().method()
              + " "
              + response.request().uri()
              + " -> "
              + response.statusCode()
              + ": "
              + response.body());
    }
  }
}
