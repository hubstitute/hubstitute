package eu.vnagy.hubstitute.core.git;

import eu.vnagy.hubstitute.core.auth.AccountAuthenticationToken;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.repo.GitIdentities;
import eu.vnagy.hubstitute.core.repo.RepoPermission;
import eu.vnagy.hubstitute.core.repo.Repos;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Optional;
import org.eclipse.jgit.http.server.GitFilter;
import org.eclipse.jgit.http.server.GitSmartHttpTools;
import org.eclipse.jgit.http.server.resolver.AsIsFileService;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.ReceiveCommand;
import org.eclipse.jgit.transport.ReceivePack;
import org.eclipse.jgit.transport.UploadPack;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Git's smart HTTP protocol (DESIGN.md §7): clone and fetch (upload-pack) and push (receive-pack),
 * served by JGit, at {@code {external-url}/{owner}/{repo}.git}.
 *
 * <p>Runs after Spring Security, which has authenticated the caller from HTTP Basic credentials
 * with a token as the password, as git clients send them to GitHub. Access follows the REST API's
 * rules: anyone may clone a public repository; pushing needs write access. As on GitHub, an
 * anonymous request for something it may not see is asked for credentials ({@code 401}), and an
 * authenticated one is told the repository doesn't exist.
 */
@Component
@Order(0)
public class GitHttpFilter extends OncePerRequestFilter {

  private static final String REPOSITORY_ID = GitHttpFilter.class.getName() + ".repositoryId";

  private final Repos repos;
  private final GitStorage storage;
  private final GitFilter jgit = new GitFilter();

  public GitHttpFilter(Repos repos, GitStorage storage) {
    this.repos = repos;
    this.storage = storage;
    jgit.setAsIsFileService(AsIsFileService.DISABLED);
    jgit.setRepositoryResolver(
        (request, name) -> GitStorage.io(() -> storage.open(Long.parseLong(name))));
    jgit.setUploadPackFactory((request, repository) -> new UploadPack(repository));
    jgit.setReceivePackFactory((request, repository) -> receivePack(request, repository));
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !GitPaths.matches(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    GitPaths.Request git = GitPaths.parse(request).orElseThrow();
    AuthenticatedAccount caller = caller();
    Optional<Repos.Visible> found = repos.find(git.owner(), git.repo(), caller);
    if (found.isEmpty()) {
      if (caller == null) {
        askForCredentials(response);
      } else {
        GitSmartHttpTools.sendError(
            request, response, HttpServletResponse.SC_NOT_FOUND, "Repository not found.");
      }
      return;
    }
    Repos.Visible visible = found.get();
    if (git.push()) {
      if (caller == null) {
        askForCredentials(response);
        return;
      }
      if (!visible.permission().atLeast(RepoPermission.WRITE)) {
        GitSmartHttpTools.sendError(
            request,
            response,
            HttpServletResponse.SC_FORBIDDEN,
            "Permission to %s.git denied to %s."
                .formatted(visible.repo().getFullName(), caller.login()));
        return;
      }
      if (visible.repo().isArchived()) {
        GitSmartHttpTools.sendError(
            request,
            response,
            HttpServletResponse.SC_FORBIDDEN,
            "This repository was archived so it is read-only.");
        return;
      }
    }
    long id = visible.repo().getId();
    request.setAttribute(REPOSITORY_ID, id);
    jgit.doFilter(new JgitRequest(request, "/" + id + "/" + git.service()), response, chain);
  }

  /**
   * Spring calls this twice: as a bean, without a filter configuration, and when the servlet
   * container initialises the filter, with one. JGit needs the latter.
   */
  @Override
  protected void initFilterBean() throws ServletException {
    if (getFilterConfig() != null) {
      jgit.init(getFilterConfig());
    }
  }

  private ReceivePack receivePack(HttpServletRequest request, Repository repository) {
    AuthenticatedAccount caller = caller();
    long id = (Long) request.getAttribute(REPOSITORY_ID);
    ReceivePack pack = new ReceivePack(repository);
    pack.setRefLogIdent(
        new PersonIdent(caller.login(), GitIdentities.noreplyEmail(caller.login())));
    // GitHub's defaults, without branch protection: force pushes and deletions are allowed.
    pack.setAllowNonFastForwards(true);
    pack.setAllowDeletes(true);
    pack.setPostReceiveHook((receivePack, commands) -> afterPush(id, repository, commands));
    return pack;
  }

  /**
   * Records the push, and makes the first branch pushed into an empty repository its default
   * branch, unless the default branch itself was pushed: GitHub does the same.
   */
  private void afterPush(long id, Repository repository, Collection<ReceiveCommand> commands) {
    repos.pushed(
        id,
        caller(),
        commands.stream()
            .filter(c -> c.getResult() == ReceiveCommand.Result.OK)
            .map(c ->
                new RefChange(
                    c.getRefName(),
                    c.getOldId().equals(ObjectId.zeroId()) ? null : c.getOldId().name(),
                    c.getNewId().equals(ObjectId.zeroId()) ? null : c.getNewId().name()))
            .toList());
    commands.stream()
        .filter(c -> c.getResult() == ReceiveCommand.Result.OK)
        .filter(c -> c.getRefName().startsWith(Constants.R_HEADS))
        .findFirst()
        .ifPresent(c ->
            GitStorage.io(() -> {
              GitStorage.adoptAsDefaultBranch(repository, c.getRefName());
              return null;
            }));
  }

  /** As GitHub: {@code 401} with a Basic challenge, so that git asks for credentials. */
  private static void askForCredentials(HttpServletResponse response) throws IOException {
    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    response.setHeader(HttpHeaders.WWW_AUTHENTICATE, GitPaths.BASIC_CHALLENGE);
    response.setContentType("text/plain");
    response.getOutputStream().write("Authentication required\n".getBytes(StandardCharsets.UTF_8));
  }

  private static AuthenticatedAccount caller() {
    return SecurityContextHolder.getContext().getAuthentication()
            instanceof AccountAuthenticationToken token
        ? token.getPrincipal()
        : null;
  }

  /** What JGit routes on: the path info, here {@code /{repositoryId}/{service}}. */
  private static final class JgitRequest extends HttpServletRequestWrapper {

    private final String pathInfo;

    JgitRequest(HttpServletRequest request, String pathInfo) {
      super(request);
      this.pathInfo = pathInfo;
    }

    @Override
    public String getServletPath() {
      return "";
    }

    @Override
    public String getPathInfo() {
      return pathInfo;
    }
  }
}
