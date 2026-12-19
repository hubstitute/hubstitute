package eu.vnagy.hubstitute.core.gitdata;

import static eu.vnagy.hubstitute.core.account.UserRepresentations.timestamp;

import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.NodeIds;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.github.model.Blob;
import eu.vnagy.hubstitute.core.github.model.GitCommit;
import eu.vnagy.hubstitute.core.github.model.GitCommitAuthor;
import eu.vnagy.hubstitute.core.github.model.GitCommitParentsInner;
import eu.vnagy.hubstitute.core.github.model.GitCommitTree;
import eu.vnagy.hubstitute.core.github.model.GitCommitVerification;
import eu.vnagy.hubstitute.core.github.model.GitRef;
import eu.vnagy.hubstitute.core.github.model.GitRefObject;
import eu.vnagy.hubstitute.core.github.model.GitTree;
import eu.vnagy.hubstitute.core.github.model.GitTreeTreeInner;
import eu.vnagy.hubstitute.core.github.model.ShortBlob;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoRepresentations;
import java.net.URI;
import java.util.Base64;
import org.eclipse.jgit.lib.Constants;
import org.springframework.stereotype.Component;

/** The Git Data API's representations. */
@Component
public class GitDataRepresentations {

  private final ApiUrls urls;

  public GitDataRepresentations(ApiUrls urls) {
    this.urls = urls;
  }

  public ShortBlob shortBlob(Repo repo, String sha) {
    return new ShortBlob(blobUrl(repo, sha).toString(), sha);
  }

  public Blob blob(Repo repo, GitData.Blob blob) {
    return new Blob(
        base64(blob.content()),
        "base64",
        blobUrl(repo, blob.sha()),
        blob.sha(),
        blob.content().length,
        NodeIds.of("Blob", repo.getId() + ":" + blob.sha()),
        null);
  }

  public GitTree tree(Repo repo, GitData.Tree tree) {
    return new GitTree(
        tree.sha(),
        objectUrl(repo, Constants.TYPE_TREE, tree.sha()),
        false,
        tree.entries().stream()
            .map(entry ->
                new GitTreeTreeInner(
                    entry.path(),
                    entry.mode(),
                    entry.type(),
                    entry.sha(),
                    entry.size() == null ? null : Math.toIntExact(entry.size()),
                    entry.type().equals(Constants.TYPE_COMMIT)
                        ? null
                        : objectUrl(repo, entry.type(), entry.sha()).toString()))
            .toList());
  }

  public GitCommit commit(Repo repo, GitStorage.Commit commit) {
    return new GitCommit(
        commit.sha(),
        NodeIds.of("Commit", repo.getId() + ":" + commit.sha()),
        objectUrl(repo, Constants.TYPE_COMMIT, commit.sha()),
        person(commit.author()),
        person(commit.committer()),
        commit.message(),
        new GitCommitTree(commit.treeSha(), objectUrl(repo, Constants.TYPE_TREE, commit.treeSha())),
        commit.parents().stream()
            .map(parent ->
                new GitCommitParentsInner(
                    parent,
                    objectUrl(repo, Constants.TYPE_COMMIT, parent),
                    commitHtmlUrl(repo, parent)))
            .toList(),
        new GitCommitVerification(
            false, RepoRepresentations.verificationReason(commit), commit.signature(), null, null),
        commitHtmlUrl(repo, commit.sha()));
  }

  public GitRef ref(Repo repo, GitData.Ref ref) {
    return new GitRef(
        ref.name(),
        NodeIds.of("Ref", repo.getId() + ":" + ref.name()),
        refUrl(repo, ref.name()),
        new GitRefObject(ref.type(), ref.sha(), objectUrl(repo, ref.type(), ref.sha())));
  }

  /** {@code /repos/{owner}/{repo}/git/refs/heads/main} for {@code refs/heads/main}. */
  public URI refUrl(Repo repo, String name) {
    return urls.apiUri("/repos/" + repo.getFullName() + "/git/" + ApiUrls.encode(name));
  }

  public URI blobUrl(Repo repo, String sha) {
    return objectUrl(repo, Constants.TYPE_BLOB, sha);
  }

  /** {@code /git/blobs/…}, {@code /git/trees/…}, {@code /git/commits/…} or {@code /git/tags/…}. */
  public URI objectUrl(Repo repo, String type, String sha) {
    return urls.apiUri("/repos/" + repo.getFullName() + "/git/" + type + "s/" + sha);
  }

  private URI commitHtmlUrl(Repo repo, String sha) {
    return urls.htmlUri("/" + repo.getFullName() + "/commit/" + sha);
  }

  private static GitCommitAuthor person(GitStorage.Person person) {
    return new GitCommitAuthor(timestamp(person.when()), person.email(), person.name());
  }

  /**
   * Base64 as GitHub writes file and blob contents, as its documented examples show: 60 characters
   * a line, each line ending in a newline.
   */
  public static String base64(byte[] content) {
    if (content.length == 0) {
      return "";
    }
    return Base64.getMimeEncoder(60, new byte[] {'\n'}).encodeToString(content) + "\n";
  }
}
