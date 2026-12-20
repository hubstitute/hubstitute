package eu.vnagy.hubstitute.core.repo;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.github.model.MinimalRepository;
import eu.vnagy.hubstitute.core.github.model.Repository;
import eu.vnagy.hubstitute.core.org.Organizations;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Lists of repositories: a user's ({@code repos/list-for-authenticated-user}) and an organisation's
 * ({@code repos/list-for-org}), with GitHub's filters and orders. hubstitute has no outside
 * collaborators and no forks, so {@code collaborator} and {@code forks} find nothing.
 */
@RestController
public class RepoListsController {

  private static final String RESOURCE = "Repository";

  private final Repos repos;
  private final Organizations organizations;
  private final RepoRepresentations representations;
  private final GitStorage git;
  private final Paginator paginator;

  public RepoListsController(
      Repos repos,
      Organizations organizations,
      RepoRepresentations representations,
      GitStorage git,
      Paginator paginator) {
    this.repos = repos;
    this.organizations = organizations;
    this.representations = representations;
    this.git = git;
    this.paginator = paginator;
  }

  /**
   * {@code repos/list-for-authenticated-user}. {@code type} is the older way of filtering, and
   * can't be combined with {@code visibility} or {@code affiliation}.
   */
  @GetMapping("/user/repos")
  public ResponseEntity<List<Repository>> listForAuthenticatedUser(
      @RequestParam(required = false) String visibility,
      @RequestParam(required = false) String affiliation,
      @RequestParam(required = false) String type,
      @RequestParam(required = false) String sort,
      @RequestParam(required = false) String direction,
      @RequestParam(required = false) String since,
      @RequestParam(required = false) String before,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    if (type != null && (visibility != null || affiliation != null)) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "type"));
    }
    Set<String> affiliations =
        affiliation == null
            ? Set.of("owner", "collaborator", "organization_member")
            : parseList(affiliation, Set.of("owner", "collaborator", "organization_member"));
    Predicate<Repo> filter = visibility(visibility == null ? "all" : visibility);
    if (type != null) {
      switch (type) {
        case "all" -> {}
        case "owner" -> affiliations = Set.of("owner");
        case "member" -> affiliations = Set.of("collaborator", "organization_member");
        case "public", "private" -> filter = visibility(type);
        default -> throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "type"));
      }
    }
    Instant after = instant(since, "since");
    Instant until = instant(before, "before");
    if (after != null) {
      filter = filter.and(repo -> repo.getUpdatedAt().isAfter(after));
    }
    if (until != null) {
      filter = filter.and(repo -> repo.getUpdatedAt().isBefore(until));
    }
    Predicate<Repo> chosen = filter;
    List<Repos.Visible> found =
        repos
            .forUser(
                caller,
                affiliations.contains("owner"),
                affiliations.contains("organization_member"))
            .stream()
            .filter(visible -> chosen.test(visible.repo()))
            .sorted(order(sort, direction, "full_name"))
            .toList();
    return page(
        found,
        visible -> representations.repository(visible, defaultBranch(visible), true),
        perPage,
        page,
        request);
  }

  /** {@code repos/list-for-org}: what the caller can see of the organisation's repositories. */
  @GetMapping("/orgs/{org}/repos")
  public ResponseEntity<List<MinimalRepository>> listForOrg(
      @PathVariable String org,
      @RequestParam(required = false) String type,
      @RequestParam(required = false) String sort,
      @RequestParam(required = false) String direction,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    Account organization = organizations.get(org);
    Predicate<Repos.Visible> filter =
        switch (type == null ? "all" : type) {
          case "all", "sources" -> visible -> true;
          case "public", "private" -> visible -> visibility(type).test(visible.repo());
          case "forks" -> visible -> false;
          // Through the membership: more than anyone may (read public repositories).
          case "member" -> visible -> visible.permission().atLeast(RepoPermission.WRITE);
          default -> throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "type"));
        };
    List<Repos.Visible> found =
        repos.forOrganization(organization, caller).stream()
            .filter(filter)
            .sorted(order(sort, direction, "created"))
            .toList();
    return page(
        found,
        visible -> representations.minimal(visible, defaultBranch(visible), caller != null),
        perPage,
        page,
        request);
  }

  private <T> ResponseEntity<List<T>> page(
      List<Repos.Visible> found,
      Function<Repos.Visible, T> representation,
      String perPage,
      String page,
      HttpServletRequest request) {
    Paginator.Page<Repos.Visible> slice = paginator.slice(found, perPage, page, request);
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    slice.link().ifPresent(link -> response.header(HttpHeaders.LINK, link));
    return response.body(slice.items().stream().map(representation).toList());
  }

  private String defaultBranch(Repos.Visible visible) {
    return git.defaultBranch(visible.repo().getId());
  }

  private static Predicate<Repo> visibility(String visibility) {
    return switch (visibility) {
      case "all" -> repo -> true;
      case "public" -> repo -> !repo.isPrivate();
      case "private" -> Repo::isPrivate;
      default -> throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "visibility"));
    };
  }

  private static Set<String> parseList(String value, Set<String> allowed) {
    Set<String> values = new HashSet<>();
    for (String item : value.split(",")) {
      String trimmed = item.trim();
      if (!allowed.contains(trimmed)) {
        throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "affiliation"));
      }
      values.add(trimmed);
    }
    return values;
  }

  private static Instant instant(String value, String field) {
    if (value == null) {
      return null;
    }
    try {
      return Instant.parse(value);
    } catch (DateTimeParseException e) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, field));
    }
  }

  /**
   * GitHub's orders: by full name (case-insensitively), or by a time, newest first unless {@code
   * direction} says otherwise. Ties go to the older repository.
   */
  private static Comparator<Repos.Visible> order(
      String sort, String direction, String defaultSort) {
    String by = sort == null ? defaultSort : sort;
    Comparator<Repo> order =
        switch (by) {
          case "full_name" ->
              Comparator.comparing((Repo repo) -> repo.getFullName().toLowerCase(Locale.ROOT));
          case "created" -> Comparator.comparing(Repo::getCreatedAt);
          case "updated" -> Comparator.comparing(Repo::getUpdatedAt);
          case "pushed" -> Comparator.comparing(Repo::getPushedAt);
          default -> throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "sort"));
        };
    boolean ascending =
        switch (direction == null ? (by.equals("full_name") ? "asc" : "desc") : direction) {
          case "asc" -> true;
          case "desc" -> false;
          default -> throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "direction"));
        };
    Comparator<Repo> directed = ascending ? order : order.reversed();
    Comparator<Repo> withTies = directed.thenComparing(Repo::getId);
    return Comparator.comparing(Repos.Visible::repo, withTies);
  }
}
