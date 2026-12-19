package eu.vnagy.hubstitute.core.compare;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.gitdata.GitData;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Comparing two commits, as GitHub does: the commits {@code head} has that {@code base} hasn't
 * ({@code git log base..head}, oldest first), and the files changed between their merge base and
 * {@code head} (a "three-dot" diff), with renames detected.
 */
@Service
public class Comparisons {

  /** GitHub's limit for the files of one comparison. */
  public static final int MAX_FILES = 300;

  private final GitStorage storage;

  public Comparisons(GitStorage storage) {
    this.storage = storage;
  }

  /**
   * @param commits all commits {@code head} has that {@code base} hasn't, oldest first
   * @param files changed files, from the merge base to {@code head}
   */
  public record Comparison(
      GitStorage.Commit base,
      GitStorage.Commit mergeBase,
      GitStorage.Commit head,
      int behindBy,
      List<GitStorage.Commit> commits,
      List<FileChange> files) {}

  /**
   * One changed file.
   *
   * @param status GitHub's: {@code added}, {@code removed}, {@code modified}, {@code renamed} or
   *     {@code copied}
   * @param sha the file's blob now (before, for a removed file)
   * @param patch the diff's hunks, or {@code null} for binary files and pure renames
   */
  public record FileChange(
      String path,
      String previousPath,
      String status,
      String sha,
      int additions,
      int deletions,
      String patch) {}

  /**
   * @param base and {@code head}: branches, tags or commit SHAs
   */
  public Comparison compare(long repositoryId, String base, String head) {
    return storage.with(
        repositoryId,
        repository -> {
          try (RevWalk walk = new RevWalk(repository)) {
            RevCommit baseCommit = walk.parseCommit(commit(repository, base));
            RevCommit headCommit = walk.parseCommit(commit(repository, head));
            walk.setRevFilter(RevFilter.MERGE_BASE);
            walk.markStart(baseCommit);
            walk.markStart(headCommit);
            RevCommit mergeBase = walk.next();
            if (mergeBase == null) {
              throw new ApiException(
                  HttpStatus.NOT_FOUND,
                  "No common ancestor between " + base + " and " + head + ".");
            }
            List<GitStorage.Commit> ahead = new ArrayList<>();
            for (RevCommit commit : between(repository, headCommit, baseCommit)) {
              ahead.add(GitStorage.commit(commit));
            }
            return new Comparison(
                GitStorage.commit(baseCommit),
                GitStorage.commit(walk.parseCommit(mergeBase)),
                GitStorage.commit(headCommit),
                between(repository, baseCommit, headCommit).size(),
                ahead,
                files(repository, mergeBase, headCommit));
          }
        });
  }

  private static ObjectId commit(Repository repository, String revision) throws IOException {
    return GitData.resolve(repository, revision + "^{commit}").orElseThrow(GitData::notFound);
  }

  /** {@code git log exclude..from}, oldest first. */
  private static List<RevCommit> between(Repository repository, RevCommit from, RevCommit exclude)
      throws IOException {
    try (RevWalk walk = new RevWalk(repository)) {
      walk.sort(RevSort.TOPO, true);
      walk.sort(RevSort.REVERSE, true);
      walk.markStart(walk.parseCommit(from));
      walk.markUninteresting(walk.parseCommit(exclude));
      List<RevCommit> commits = new ArrayList<>();
      for (RevCommit commit : walk) {
        commits.add(commit);
      }
      return commits;
    }
  }

  private static List<FileChange> files(Repository repository, RevCommit from, RevCommit to)
      throws IOException {
    ByteArrayOutputStream patch = new ByteArrayOutputStream();
    try (DiffFormatter formatter = new DiffFormatter(patch)) {
      formatter.setRepository(repository);
      formatter.setDetectRenames(true);
      List<FileChange> files = new ArrayList<>();
      for (DiffEntry entry : formatter.scan(from.getTree(), to.getTree())) {
        if (files.size() == MAX_FILES) {
          break;
        }
        patch.reset();
        formatter.format(entry);
        files.add(change(entry, patch.toString(StandardCharsets.UTF_8)));
      }
      return files;
    }
  }

  private static FileChange change(DiffEntry entry, String formatted) {
    boolean removed = entry.getChangeType() == DiffEntry.ChangeType.DELETE;
    String status =
        switch (entry.getChangeType()) {
          case ADD -> "added";
          case DELETE -> "removed";
          case MODIFY -> "modified";
          case RENAME -> "renamed";
          case COPY -> "copied";
        };
    // The hunks follow git's header lines; binary files and pure renames have none.
    int hunks = formatted.indexOf("\n@@");
    String patch = null;
    int additions = 0;
    int deletions = 0;
    if (hunks >= 0) {
      patch = formatted.substring(hunks + 1).stripTrailing();
      for (String line : patch.split("\n")) {
        if (line.startsWith("+")) {
          additions++;
        } else if (line.startsWith("-")) {
          deletions++;
        }
      }
    }
    boolean renamed =
        entry.getChangeType() == DiffEntry.ChangeType.RENAME
            || entry.getChangeType() == DiffEntry.ChangeType.COPY;
    return new FileChange(
        removed ? entry.getOldPath() : entry.getNewPath(),
        renamed ? entry.getOldPath() : null,
        status,
        (removed ? entry.getOldId() : entry.getNewId()).name(),
        additions,
        deletions,
        patch);
  }
}
