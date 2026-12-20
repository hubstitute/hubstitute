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
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Comparing two commits, as GitHub does: the commits {@code head} has that {@code base} hasn't
 * ({@code git log base..head}, oldest first), and the files changed between their merge base and
 * {@code head} (a "three-dot" diff), with renames detected. And what one commit changed, from its
 * first parent.
 */
@Service
public class Comparisons {

  /** GitHub's limit for the files of one comparison. */
  public static final int MAX_FILES = 300;

  /** GitHub's limit for the files of one commit, over all pages. */
  public static final int MAX_COMMIT_FILES = 3000;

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
   * A commit and what it changed.
   *
   * @param files from its first parent, or from nothing for a root commit
   */
  public record CommitChanges(GitStorage.Commit commit, List<FileChange> files) {}

  /**
   * @param ref a branch, tag or commit SHA (abbreviated or not)
   * @throws ApiException {@code 422}, as GitHub's, if it isn't a commit
   */
  public CommitChanges commit(long repositoryId, String ref) {
    return storage.with(
        repositoryId,
        repository -> {
          try (RevWalk walk = new RevWalk(repository)) {
            ObjectId id =
                GitData.resolve(repository, ref + "^{commit}")
                    .orElseThrow(
                        () -> ApiException.unprocessable("No commit found for SHA: " + ref));
            RevCommit commit = walk.parseCommit(id);
            AbstractTreeIterator before = new EmptyTreeIterator();
            if (commit.getParentCount() > 0) {
              CanonicalTreeParser parent = new CanonicalTreeParser();
              try (ObjectReader reader = repository.newObjectReader()) {
                parent.reset(reader, walk.parseCommit(commit.getParent(0)).getTree());
              }
              before = parent;
            }
            CanonicalTreeParser after = new CanonicalTreeParser();
            try (ObjectReader reader = repository.newObjectReader()) {
              after.reset(reader, commit.getTree());
            }
            return new CommitChanges(
                GitStorage.commit(commit), files(repository, before, after, MAX_COMMIT_FILES));
          }
        });
  }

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
    try (ObjectReader reader = repository.newObjectReader()) {
      CanonicalTreeParser before = new CanonicalTreeParser();
      before.reset(reader, from.getTree());
      CanonicalTreeParser after = new CanonicalTreeParser();
      after.reset(reader, to.getTree());
      return files(repository, before, after, MAX_FILES);
    }
  }

  private static List<FileChange> files(
      Repository repository, AbstractTreeIterator from, AbstractTreeIterator to, int max)
      throws IOException {
    ByteArrayOutputStream patch = new ByteArrayOutputStream();
    try (DiffFormatter formatter = new DiffFormatter(patch)) {
      formatter.setRepository(repository);
      formatter.setDetectRenames(true);
      List<FileChange> files = new ArrayList<>();
      for (DiffEntry entry : formatter.scan(from, to)) {
        if (files.size() == max) {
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
