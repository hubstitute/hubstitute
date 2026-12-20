package eu.vnagy.hubstitute.executor.act;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sits in front of act's artifact server, for a run (DESIGN.md §8, "Artifacts and caches"): jobs
 * reach act's artifact server through it.
 *
 * <p>act signs the blob upload and download URLs it hands out with padded base64url, and {@code
 * actions/upload-artifact} v5 and later (newer {@code @azure/storage-blob}) drop the padding from
 * the {@code sig} parameter when they use the URL, which act then rejects with an empty {@code
 * 401}. The proxy puts the padding back. Since it forwards to act on another address, it also
 * points the signed URLs in act's responses back at itself (act doesn't sign the host).
 *
 * <p>TODO: remove once act accepts unpadded signatures in a release (nektos/act#6021, fix proposed
 * in nektos/act#6099), and pin that release.
 */
final class ArtifactServerProxy implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(ArtifactServerProxy.class);

  private static final Pattern SIG = Pattern.compile("(^|&)sig=([^&]*)");

  /** Headers the proxy doesn't pass on: hop-by-hop, or set by the HTTP client itself. */
  private static final Set<String> SKIPPED =
      Set.of(
          "connection",
          "content-length",
          "expect",
          "host",
          "keep-alive",
          "transfer-encoding",
          "upgrade",
          "proxy-connection",
          "te",
          "trailer");

  private final HttpServer server;
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private final HttpClient client;
  private final String target;
  private final String targetAuthority;
  private final String authority;

  /**
   * Listens on {@code address} (a free port), forwarding to act's artifact server on {@code
   * 127.0.0.1:targetPort}.
   */
  ArtifactServerProxy(String address, int targetPort) throws IOException {
    this.server = HttpServer.create(new InetSocketAddress(InetAddress.getByName(address), 0), 0);
    this.targetAuthority = "127.0.0.1:" + targetPort;
    this.target = "http://" + targetAuthority;
    this.authority = authority(address, server.getAddress().getPort());
    this.client =
        HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).executor(threads).build();
    server.setExecutor(threads);
    server.createContext("/", this::forward);
    server.start();
  }

  /** What jobs are told act's artifact server is: {@code ACTIONS_RUNTIME_URL}. */
  String url() {
    return "http://" + authority + "/";
  }

  @Override
  public void close() {
    server.stop(0);
    client.close();
    threads.close();
  }

  private void forward(HttpExchange exchange) throws IOException {
    try (exchange) {
      URI uri = exchange.getRequestURI();
      String query = uri.getRawQuery();
      String path = uri.getRawPath() + (query == null ? "" : "?" + padded(query));
      long length = length(exchange);
      HttpRequest.BodyPublisher body =
          length == 0
              ? HttpRequest.BodyPublishers.noBody()
              : length > 0
                  ? HttpRequest.BodyPublishers.fromPublisher(
                      HttpRequest.BodyPublishers.ofInputStream(exchange::getRequestBody), length)
                  : HttpRequest.BodyPublishers.ofInputStream(exchange::getRequestBody);
      HttpRequest.Builder request =
          HttpRequest.newBuilder(URI.create(target + path))
              .method(exchange.getRequestMethod(), body);
      exchange
          .getRequestHeaders()
          .forEach((name, values) -> {
            if (!SKIPPED.contains(name.toLowerCase(Locale.ROOT))) {
              values.forEach(value -> request.header(name, value));
            }
          });
      HttpResponse<InputStream> response =
          client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
      response
          .headers()
          .map()
          .forEach((name, values) -> {
            if (!SKIPPED.contains(name.toLowerCase(Locale.ROOT))) {
              exchange.getResponseHeaders().put(name, List.copyOf(values));
            }
          });
      try (InputStream in = response.body()) {
        boolean json =
            response
                .headers()
                .firstValue("content-type")
                .filter(type -> type.toLowerCase(Locale.ROOT).contains("json"))
                .isPresent();
        if (json) {
          byte[] rewritten =
              new String(in.readAllBytes(), StandardCharsets.UTF_8)
                  .replace(targetAuthority, authority)
                  .getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(
              response.statusCode(), rewritten.length == 0 ? -1 : rewritten.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(rewritten);
          }
        } else {
          // HttpServer's lengths: -1 for no body, 0 for one of unknown length (chunked).
          long declared = response.headers().firstValueAsLong("content-length").orElse(-1);
          exchange.sendResponseHeaders(
              response.statusCode(), declared == 0 ? -1 : declared < 0 ? 0 : declared);
          try (OutputStream out = exchange.getResponseBody()) {
            in.transferTo(out);
          }
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (IOException | RuntimeException e) {
      LOG.warn("Couldn't forward {} to act's artifact server", exchange.getRequestURI(), e);
      throw e;
    }
  }

  /** The request body's length; {@code -1} if unknown (chunked). */
  private static long length(HttpExchange exchange) {
    String declared = exchange.getRequestHeaders().getFirst("Content-Length");
    if (declared != null) {
      return Long.parseLong(declared.strip());
    }
    String encoding = exchange.getRequestHeaders().getFirst("Transfer-Encoding");
    return encoding == null ? 0 : -1;
  }

  /** The query, with the {@code sig} parameter's base64 padding put back. */
  static String padded(String query) {
    Matcher sig = SIG.matcher(query);
    if (!sig.find()) {
      return query;
    }
    // Unpadded base64 is never 1 more than a multiple of 4 long; an encoded value is left alone.
    String value = sig.group(2);
    int missing = (4 - value.length() % 4) % 4;
    if (missing == 0 || missing == 3 || value.contains("%")) {
      return query;
    }
    return query.substring(0, sig.end(2)) + "=".repeat(missing) + query.substring(sig.end(2));
  }

  private static String authority(String address, int port) {
    return (address.contains(":") ? "[" + address + "]" : address) + ":" + port;
  }
}
