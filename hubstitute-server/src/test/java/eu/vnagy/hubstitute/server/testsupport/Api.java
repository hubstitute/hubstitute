package eu.vnagy.hubstitute.server.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A plain HTTP client, for what a GitHub client library hides: exact status codes, headers and
 * error bodies.
 */
public final class Api {

  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final String baseUrl;

  public Api(String baseUrl) {
    this.baseUrl = baseUrl;
  }

  /** A request to {@code path}; {@code headers} are name-value pairs. */
  public Response send(String method, String path, String... headers) {
    return send(method, path, null, headers);
  }

  /**
   * A request with a JSON body ({@code null} for none). Redirects aren't followed, so that tests
   * see them.
   */
  public Response send(String method, String path, String jsonBody, String... headers) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(baseUrl + path))
            .method(
                method,
                jsonBody == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(jsonBody));
    if (jsonBody != null && !hasHeader(headers, "Content-Type")) {
      request.header("Content-Type", "application/json");
    }
    if (headers.length > 0) {
      request.headers(headers);
    }
    try {
      return new Response(HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString()));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static boolean hasHeader(String[] headers, String name) {
    for (int i = 0; i < headers.length; i += 2) {
      if (headers[i].equalsIgnoreCase(name)) {
        return true;
      }
    }
    return false;
  }

  public Response get(String path, String... headers) {
    return send("GET", path, headers);
  }

  public Response get(String path, Token token) {
    return get(path, bearer(token));
  }

  public Response post(String path, String jsonBody, String... headers) {
    return send("POST", path, jsonBody, headers);
  }

  public Response put(String path, String jsonBody, String... headers) {
    return send("PUT", path, jsonBody, headers);
  }

  public Response patch(String path, String jsonBody, String... headers) {
    return send("PATCH", path, jsonBody, headers);
  }

  public Response delete(String path, String... headers) {
    return send("DELETE", path, null, headers);
  }

  /** The {@code Authorization} header for a JWT. */
  public static String[] bearer(Token token) {
    return new String[] {"Authorization", "Bearer " + token.serialize()};
  }

  /** The {@code Authorization} header for a hubstitute token, in GitHub's PAT style. */
  public static String[] token(String secret) {
    return new String[] {"Authorization", "token " + secret};
  }

  /** A JSON object from name-value pairs; values are written as JSON (strings, lists, …). */
  public static String json(Object... namesAndValues) {
    var object = JSON.createObjectNode();
    for (int i = 0; i < namesAndValues.length; i += 2) {
      object.set((String) namesAndValues[i], JSON.valueToTree(namesAndValues[i + 1]));
    }
    return object.toString();
  }

  public record Response(HttpResponse<String> raw) {

    public int status() {
      return raw.statusCode();
    }

    public String header(String name) {
      return raw.headers().firstValue(name).orElse(null);
    }

    public JsonNode json() {
      return JSON.readTree(raw.body());
    }

    public String body() {
      return raw.body();
    }
  }
}
