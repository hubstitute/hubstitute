package eu.vnagy.hubstitute.core.contents;

import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.NodeIds;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.gitdata.GitDataRepresentations;
import eu.vnagy.hubstitute.core.github.model.ContentDirectoryInner;
import eu.vnagy.hubstitute.core.github.model.ContentFile;
import eu.vnagy.hubstitute.core.github.model.ContentSubmodule;
import eu.vnagy.hubstitute.core.github.model.ContentSymlink;
import eu.vnagy.hubstitute.core.github.model.ContentTreeEntriesInnerLinks;
import eu.vnagy.hubstitute.core.github.model.FileCommit;
import eu.vnagy.hubstitute.core.github.model.FileCommitCommit;
import eu.vnagy.hubstitute.core.github.model.FileCommitCommitAuthor;
import eu.vnagy.hubstitute.core.github.model.FileCommitCommitParentsInner;
import eu.vnagy.hubstitute.core.github.model.FileCommitCommitTree;
import eu.vnagy.hubstitute.core.github.model.FileCommitCommitVerification;
import eu.vnagy.hubstitute.core.github.model.FileCommitContent;
import eu.vnagy.hubstitute.core.github.model.FileCommitContentLinks;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoRepresentations;
import java.net.URI;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import org.eclipse.jgit.lib.Constants;
import org.springframework.stereotype.Component;

/**
 * The Contents API's representations.
 *
 * <p>{@code download_url} is always {@code null}: hubstitute doesn't serve raw files. The content
 * is in the response (files) or one request away ({@code url}). Submodules have no {@code git_url}
 * or {@code html_url}, as GitHub answers for submodules it doesn't host.
 */
@Component
public class ContentRepresentations {

  private final ApiUrls urls;
  private final GitDataRepresentations gitData;

  public ContentRepresentations(ApiUrls urls, GitDataRepresentations gitData) {
    this.urls = urls;
    this.gitData = gitData;
  }

  /**
   * A path's content: a file, a directory (a list), a symlink or a submodule.
   *
   * @param ref what the request asked for, or the default branch
   */
  public Object content(Repo repo, Contents.Content content, String ref) {
    return switch (content) {
      case Contents.File file ->
          new ContentFile(
              ContentFile.TypeEnum.FILE,
              "base64",
              file.content().length,
              name(file.path()),
              file.path(),
              GitDataRepresentations.base64(file.content()),
              file.sha(),
              url(repo, file.path(), ref),
              gitUrl(repo, Constants.TYPE_BLOB, file.sha()),
              htmlUrl(repo, "blob", ref, file.path()),
              null,
              links(repo, file.path(), ref, Constants.TYPE_BLOB, file.sha(), "blob"),
              null,
              null);
      case Contents.Directory directory ->
          directory.entries().stream().map(entry -> entry(repo, entry, ref)).toList();
      case Contents.Symlink symlink ->
          new ContentSymlink(
              ContentSymlink.TypeEnum.SYMLINK,
              symlink.target(),
              symlink.target().length(),
              name(symlink.path()),
              symlink.path(),
              symlink.sha(),
              url(repo, symlink.path(), ref),
              gitUrl(repo, Constants.TYPE_BLOB, symlink.sha()),
              htmlUrl(repo, "blob", ref, symlink.path()),
              null,
              links(repo, symlink.path(), ref, Constants.TYPE_BLOB, symlink.sha(), "blob"));
      case Contents.Submodule submodule ->
          new ContentSubmodule(
              ContentSubmodule.TypeEnum.SUBMODULE,
              URI.create(submodule.url()),
              0,
              name(submodule.path()),
              submodule.path(),
              submodule.sha(),
              url(repo, submodule.path(), ref),
              null,
              null,
              null,
              new ContentTreeEntriesInnerLinks(null, null, url(repo, submodule.path(), ref)));
    };
  }

  private ContentDirectoryInner entry(Repo repo, Contents.Entry entry, String ref) {
    boolean submodule = entry.type().equals("submodule");
    boolean directory = entry.type().equals("dir");
    String gitType = directory ? Constants.TYPE_TREE : Constants.TYPE_BLOB;
    String htmlKind = directory ? "tree" : "blob";
    URI self = url(repo, entry.path(), ref);
    return new ContentDirectoryInner(
        ContentDirectoryInner.TypeEnum.fromValue(entry.type()),
        Math.toIntExact(entry.size()),
        name(entry.path()),
        entry.path(),
        null,
        entry.sha(),
        self,
        submodule ? null : gitUrl(repo, gitType, entry.sha()),
        submodule ? null : htmlUrl(repo, htmlKind, ref, entry.path()),
        null,
        submodule
            ? new ContentTreeEntriesInnerLinks(null, null, self)
            : links(repo, entry.path(), ref, gitType, entry.sha(), htmlKind));
  }

  /** {@code repos/create-or-update-file-contents} and {@code repos/delete-file}. */
  public FileCommit fileCommit(Repo repo, Contents.Changed changed) {
    Contents.File file = changed.file();
    FileCommitContent content = null;
    if (file != null) {
      String ref = changed.branch();
      String self = url(repo, file.path(), ref).toString();
      String git = gitUrl(repo, Constants.TYPE_BLOB, file.sha()).toString();
      String html = htmlUrl(repo, "blob", ref, file.path()).toString();
      content =
          new FileCommitContent(
              name(file.path()),
              file.path(),
              file.sha(),
              file.content().length,
              self,
              html,
              git,
              null,
              "file",
              new FileCommitContentLinks(self, git, html));
    }
    GitStorage.Commit commit = changed.commit();
    return new FileCommit(
        content,
        new FileCommitCommit(
            commit.sha(),
            NodeIds.of("Commit", repo.getId() + ":" + commit.sha()),
            gitData.objectUrl(repo, Constants.TYPE_COMMIT, commit.sha()).toString(),
            commitHtmlUrl(repo, commit.sha()),
            person(commit.author()),
            person(commit.committer()),
            commit.message(),
            new FileCommitCommitTree(
                gitData.objectUrl(repo, Constants.TYPE_TREE, commit.treeSha()).toString(),
                commit.treeSha()),
            commit.parents().stream()
                .map(parent ->
                    new FileCommitCommitParentsInner(
                        gitData.objectUrl(repo, Constants.TYPE_COMMIT, parent).toString(),
                        commitHtmlUrl(repo, parent),
                        parent))
                .toList(),
            new FileCommitCommitVerification(
                false, RepoRepresentations.verificationReason(commit), null, null, null)));
  }

  private ContentTreeEntriesInnerLinks links(
      Repo repo, String path, String ref, String gitType, String sha, String htmlKind) {
    return new ContentTreeEntriesInnerLinks(
        gitUrl(repo, gitType, sha), htmlUrl(repo, htmlKind, ref, path), url(repo, path, ref));
  }

  /** {@code /repos/{owner}/{repo}/contents/{path}?ref={ref}} */
  public URI url(Repo repo, String path, String ref) {
    return urls.apiUri(
        "/repos/"
            + repo.getFullName()
            + "/contents/"
            + ApiUrls.encode(path)
            + "?ref="
            + ApiUrls.encodeQuery(ref));
  }

  private URI gitUrl(Repo repo, String type, String sha) {
    return gitData.objectUrl(repo, type, sha);
  }

  private URI htmlUrl(Repo repo, String kind, String ref, String path) {
    return urls.htmlUri(
        "/"
            + repo.getFullName()
            + "/"
            + kind
            + "/"
            + ApiUrls.encode(ref)
            + "/"
            + ApiUrls.encode(path));
  }

  private String commitHtmlUrl(Repo repo, String sha) {
    return urls.htmlUri("/" + repo.getFullName() + "/commit/" + sha).toString();
  }

  private static FileCommitCommitAuthor person(GitStorage.Person person) {
    return new FileCommitCommitAuthor(
        DateTimeFormatter.ISO_INSTANT.format(person.when().truncatedTo(ChronoUnit.SECONDS)),
        person.name(),
        person.email());
  }

  private static String name(String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }
}
