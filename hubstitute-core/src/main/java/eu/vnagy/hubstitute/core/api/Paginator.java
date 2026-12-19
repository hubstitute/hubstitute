package eu.vnagy.hubstitute.core.api;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * GitHub's pagination (DESIGN.md §4): {@code per_page} (default 30, at most 100) and {@code page}
 * (from 1), and an RFC 8288 {@code Link} header with {@code first}, {@code prev}, {@code next} and
 * {@code last}, whichever apply. Values that aren't numbers are ignored, as GitHub ignores them.
 */
@Component
public class Paginator {

  public static final int DEFAULT_PER_PAGE = 30;
  public static final int MAX_PER_PAGE = 100;

  private final ApiUrls urls;

  public Paginator(ApiUrls urls) {
    this.urls = urls;
  }

  /** One page of {@code all}, with its {@code Link} header. */
  public <T> ResponseEntity<List<T>> page(
      List<T> all, String perPageParameter, String pageParameter, HttpServletRequest request) {
    Page<T> page = slice(all, perPageParameter, pageParameter, request);
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    page.link().ifPresent(link -> response.header(HttpHeaders.LINK, link));
    return response.body(page.items());
  }

  /** One page, and the {@code Link} header for it (if there's more than one page). */
  public record Page<T>(List<T> items, Optional<String> link) {}

  public <T> Page<T> slice(
      List<T> all, String perPageParameter, String pageParameter, HttpServletRequest request) {
    int perPage = Math.min(positive(perPageParameter, DEFAULT_PER_PAGE), MAX_PER_PAGE);
    int page = pageNumber(pageParameter);
    int lastPage = Math.max(1, (all.size() + perPage - 1) / perPage);
    long from = Math.min((long) (page - 1) * perPage, all.size());
    long to = Math.min(from + perPage, all.size());

    List<String> links = new ArrayList<>();
    String base =
        urls.api(request.getRequestURI())
            + (request.getQueryString() == null ? "" : "?" + request.getQueryString());
    if (page > 1) {
      links.add(link(base, Math.min(page - 1, lastPage), "prev"));
    }
    if (page < lastPage) {
      links.add(link(base, page + 1, "next"));
      links.add(link(base, lastPage, "last"));
    }
    if (page > 1) {
      links.add(link(base, 1, "first"));
    }
    return new Page<>(
        all.subList((int) from, (int) to),
        links.isEmpty() ? Optional.empty() : Optional.of(String.join(", ", links)));
  }

  private static String link(String base, int page, String rel) {
    String url =
        UriComponentsBuilder.fromUriString(base)
            .replaceQueryParam("page", page)
            .build()
            .toUriString();
    return "<" + url + ">; rel=\"" + rel + "\"";
  }

  /** The page a {@code page} parameter asks for: from 1, the first if it's not a number. */
  public static int pageNumber(String pageParameter) {
    return positive(pageParameter, 1);
  }

  private static int positive(String parameter, int fallback) {
    if (parameter == null) {
      return fallback;
    }
    try {
      int value = Integer.parseInt(parameter.strip());
      return value > 0 ? value : fallback;
    } catch (NumberFormatException e) {
      return fallback;
    }
  }
}
