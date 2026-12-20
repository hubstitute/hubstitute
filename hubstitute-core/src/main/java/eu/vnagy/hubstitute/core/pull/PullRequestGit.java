package eu.vnagy.hubstitute.core.pull;

import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.repo.GitIdentities;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.merge.MergeStrategy;
import org.eclipse.jgit.merge.ThreeWayMerger;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.util.io.DisabledOutputStream;
import org.springframework.stereotype.Component;

/**
 * What pull requests do in git: where their branches point, how they relate, whether they merge,
 * and merging them.
 *
 * <p>Merges are computed in memory, without a working tree. Checking mergeability writes the trees
 * a merge would have into the repository, without any commit or ref, like the test merge commits
 * GitHub makes; they're only ever written once, as the same inputs give the same trees.
 */
@Component
public class PullRequestGit {

  private final GitStorage storage;

  public PullRequestGit(GitStorage storage) {
    this.storage = storage;
  }

  /** How a head relates to a base. */
  public enum Relation {
    /** The head has commits the base hasn't. */
    AHEAD,
    /** Everything in the head is in the base already. */
    NO_COMMITS,
    /** They have no commit in common. */
    UNRELATED
  }

  /**
   * The changes a pull request brings: from the merge base to the head.
   *
   * @param commits the commits the head has that the base hasn't
   */
  public record Stats(int commits, int additions, int deletions, int changedFiles) {}

  /**
   * Whether the head merges into the base (as a merge or squash commit), and whether its commits
   * rebase onto it, both without conflicts.
   */
  public record Mergeability(boolean mergeable, boolean rebaseable) {}

  /** How a pull request is merged. */
  public enum Method {
    MERGE,
    SQUASH,
    REBASE
  }

  /** The merge can't be done: conflicts, or the base moved meanwhile. */
  public static final class MergeFailed extends Exception {
    private final boolean conflict;

    MergeFailed(boolean conflict) {
      super(conflict ? "conflict" : "base moved", null, false, false);
      this.conflict = conflict;
    }

    /** Conflicts, or else the base branch moved while merging. */
    public boolean conflict() {
      return conflict;
    }
  }

  /** Where a ref points, if it exists. */
  public Optional<String> ref(long repositoryId, String name) {
    return storage.with(
        repositoryId,
        repository -> {
          Ref ref = repository.exactRef(name);
          return ref == null || ref.getObjectId() == null
              ? Optional.<String>empty()
              : Optional.of(ref.getObjectId().name());
        });
  }

  /** Where the branch points, if it exists. */
  public Optional<String> branch(long repositoryId, String name) {
    return storage.branch(repositoryId, name).map(GitStorage.Branch::sha);
  }

  public Relation relation(long repositoryId, String baseSha, String headSha) {
    return storage.with(
        repositoryId,
        repository -> {
          try (RevWalk walk = new RevWalk(repository)) {
            RevCommit base = walk.parseCommit(ObjectId.fromString(baseSha));
            RevCommit head = walk.parseCommit(ObjectId.fromString(headSha));
            RevCommit mergeBase = mergeBase(walk, base, head);
            if (mergeBase == null) {
              return Relation.UNRELATED;
            }
            return mergeBase.equals(head) ? Relation.NO_COMMITS : Relation.AHEAD;
          }
        });
  }

  public Stats stats(long repositoryId, String baseSha, String headSha) {
    return storage.with(
        repositoryId,
        repository -> {
          try (RevWalk walk = new RevWalk(repository);
              DiffFormatter diff = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
            RevCommit base = walk.parseCommit(ObjectId.fromString(baseSha));
            RevCommit head = walk.parseCommit(ObjectId.fromString(headSha));
            RevCommit mergeBase = mergeBase(walk, base, head);
            if (mergeBase == null) {
              return new Stats(0, 0, 0, 0);
            }
            diff.setRepository(repository);
            diff.setDetectRenames(true);
            int additions = 0;
            int deletions = 0;
            List<DiffEntry> files = diff.scan(mergeBase.getTree(), head.getTree());
            for (DiffEntry file : files) {
              for (Edit edit : diff.toFileHeader(file).toEditList()) {
                additions += edit.getLengthB();
                deletions += edit.getLengthA();
              }
            }
            return new Stats(
                commits(repository, head, base).size(), additions, deletions, files.size());
          }
        });
  }

  public Mergeability mergeability(long repositoryId, String baseSha, String headSha) {
    return storage.with(
        repositoryId,
        repository -> {
          try (ObjectInserter inserter = repository.newObjectInserter();
              RevWalk walk = new RevWalk(inserter.newReader())) {
            RevCommit base = walk.parseCommit(ObjectId.fromString(baseSha));
            RevCommit head = walk.parseCommit(ObjectId.fromString(headSha));
            boolean mergeable = mergedTree(repository, inserter, base, head) != null;
            boolean rebaseable = rebase(repository, inserter, base, head, null) != null;
            inserter.flush();
            return new Mergeability(mergeable, rebaseable);
          }
        });
  }

  /**
   * Merges the head into the base branch, which must still point at {@code baseSha}.
   *
   * @param message the commit message of a merge or squash commit; a rebase keeps the messages
   * @param author of a merge or squash commit; a rebase keeps the authors
   * @return the new tip of the base branch
   */
  public String merge(
      long repositoryId,
      Method method,
      String baseRef,
      String baseSha,
      String headSha,
      String message,
      PersonIdent author,
      PersonIdent committer)
      throws MergeFailed {
    Outcome outcome =
        storage.with(
            repositoryId,
            repository -> {
              try (ObjectInserter inserter = repository.newObjectInserter();
                  RevWalk walk = new RevWalk(inserter.newReader())) {
                RevCommit base = walk.parseCommit(ObjectId.fromString(baseSha));
                RevCommit head = walk.parseCommit(ObjectId.fromString(headSha));
                ObjectId tip;
                if (method == Method.REBASE) {
                  tip = rebase(repository, inserter, base, head, committer);
                } else {
                  ObjectId tree = mergedTree(repository, inserter, base, head);
                  tip =
                      tree == null
                          ? null
                          : commit(
                              inserter,
                              tree,
                              method == Method.MERGE ? List.of(base, head) : List.of(base),
                              message,
                              author,
                              committer);
                }
                if (tip == null) {
                  return new Outcome(null, true);
                }
                inserter.flush();
                RefUpdate update = repository.updateRef(Constants.R_HEADS + baseRef);
                update.setExpectedOldObjectId(base);
                update.setNewObjectId(tip);
                update.setRefLogIdent(committer);
                update.setRefLogMessage("merge pull request", false);
                RefUpdate.Result result = update.update(walk);
                if (result != RefUpdate.Result.FAST_FORWARD
                    && result != RefUpdate.Result.NO_CHANGE) {
                  return new Outcome(null, false);
                }
                return new Outcome(tip.name(), false);
              }
            });
    if (outcome.sha() == null) {
      throw new MergeFailed(outcome.conflict());
    }
    return outcome.sha();
  }

  /** The new tip; or none, because of conflicts or because the base moved. */
  private record Outcome(String sha, boolean conflict) {}

  /** Who makes pull requests' merge commits ({@code refs/pull/N/merge}). */
  private static final String MERGER = "hubstitute";

  /**
   * Keeps a pull request's refs up to date, as GitHub does: {@code refs/pull/N/head} at the head,
   * and {@code refs/pull/N/merge} at a commit merging the head into the base, which {@code
   * pull_request} runs run. With conflicts, there's no merge commit, and no merge ref.
   *
   * @return the merge commit; empty on conflicts
   */
  public Optional<String> updatePullRefs(
      long repositoryId, int number, String baseSha, String headSha) {
    return storage.with(
        repositoryId,
        repository -> {
          String prefix = "refs/pull/" + number + "/";
          try (ObjectInserter inserter = repository.newObjectInserter();
              RevWalk walk = new RevWalk(inserter.newReader())) {
            RevCommit base = walk.parseCommit(ObjectId.fromString(baseSha));
            RevCommit head = walk.parseCommit(ObjectId.fromString(headSha));
            force(repository, prefix + "head", head);
            ObjectId tree = mergedTree(repository, inserter, base, head);
            if (tree == null) {
              inserter.flush();
              if (repository.exactRef(prefix + "merge") != null) {
                RefUpdate update = repository.updateRef(prefix + "merge");
                update.setForceUpdate(true);
                update.delete();
              }
              return Optional.<String>empty();
            }
            PersonIdent merger = new PersonIdent(MERGER, GitIdentities.noreplyEmail(MERGER));
            CommitBuilder commit = new CommitBuilder();
            commit.setTreeId(tree);
            commit.setParentIds(base, head);
            commit.setAuthor(merger);
            commit.setCommitter(merger);
            commit.setMessage("Merge " + headSha + " into " + baseSha + "\n");
            ObjectId merge = inserter.insert(commit);
            inserter.flush();
            force(repository, prefix + "merge", merge);
            return Optional.of(merge.name());
          }
        });
  }

  private static void force(Repository repository, String name, ObjectId to) throws IOException {
    RefUpdate update = repository.updateRef(name);
    update.setNewObjectId(to);
    update.setForceUpdate(true);
    update.update();
  }

  /** The files a pull request changes: from the merge base to the head. */
  public List<String> changedFiles(long repositoryId, String baseSha, String headSha) {
    return storage.with(
        repositoryId,
        repository -> {
          try (RevWalk walk = new RevWalk(repository);
              DiffFormatter diff = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
            RevCommit base = walk.parseCommit(ObjectId.fromString(baseSha));
            RevCommit head = walk.parseCommit(ObjectId.fromString(headSha));
            RevCommit mergeBase = mergeBase(walk, base, head);
            if (mergeBase == null) {
              return List.<String>of();
            }
            diff.setRepository(repository);
            List<String> files = new ArrayList<>();
            for (DiffEntry entry : diff.scan(mergeBase.getTree(), head.getTree())) {
              files.add(
                  entry.getChangeType() == DiffEntry.ChangeType.DELETE
                      ? entry.getOldPath()
                      : entry.getNewPath());
            }
            return files;
          }
        });
  }

  /** Deletes the branch, if it still points at {@code sha}. */
  public void deleteBranch(long repositoryId, String name, String sha, PersonIdent who) {
    storage.with(
        repositoryId,
        repository -> {
          Ref ref = repository.exactRef(Constants.R_HEADS + name);
          if (ref != null && ref.getObjectId().name().equals(sha)) {
            RefUpdate update = repository.updateRef(ref.getName());
            update.setExpectedOldObjectId(ref.getObjectId());
            update.setForceUpdate(true);
            update.setRefLogIdent(who);
            update.delete();
          }
          return null;
        });
  }

  /** The commits {@code head} has that {@code base} hasn't, oldest first. */
  public List<GitStorage.Commit> commits(long repositoryId, String baseSha, String headSha) {
    return storage.with(
        repositoryId,
        repository -> {
          try (RevWalk walk = new RevWalk(repository)) {
            List<GitStorage.Commit> commits = new ArrayList<>();
            for (RevCommit commit :
                commits(
                    repository,
                    walk.parseCommit(ObjectId.fromString(headSha)),
                    walk.parseCommit(ObjectId.fromString(baseSha)))) {
              commits.add(GitStorage.commit(commit));
            }
            return commits;
          }
        });
  }

  private static RevCommit mergeBase(RevWalk walk, RevCommit base, RevCommit head)
      throws IOException {
    walk.reset();
    walk.setRevFilter(RevFilter.MERGE_BASE);
    walk.markStart(base);
    walk.markStart(head);
    RevCommit mergeBase = walk.next();
    walk.reset();
    walk.setRevFilter(RevFilter.ALL);
    return mergeBase;
  }

  /** {@code git log base..head}, oldest first. */
  private static List<RevCommit> commits(Repository repository, RevCommit head, RevCommit base)
      throws IOException {
    try (RevWalk walk = new RevWalk(repository)) {
      walk.sort(RevSort.TOPO, true);
      walk.sort(RevSort.REVERSE, true);
      walk.markStart(walk.parseCommit(head));
      walk.markUninteresting(walk.parseCommit(base));
      List<RevCommit> commits = new ArrayList<>();
      for (RevCommit commit : walk) {
        commits.add(commit);
      }
      return commits;
    }
  }

  /** The tree of merging {@code head} into {@code base}, or {@code null} on conflicts. */
  private static ObjectId mergedTree(
      Repository repository, ObjectInserter inserter, RevCommit base, RevCommit head)
      throws IOException {
    ThreeWayMerger merger =
        (ThreeWayMerger) MergeStrategy.RECURSIVE.newMerger(inserter, repository.getConfig());
    return merger.merge(base, head) ? merger.getResultTreeId() : null;
  }

  /**
   * Replays the head's commits onto the base, as {@code git rebase} does: merge commits are left
   * out, and so are commits whose changes the base has already. Without a committer, only checks
   * whether that works. Returns the new tip, or {@code null} on conflicts.
   */
  private static ObjectId rebase(
      Repository repository,
      ObjectInserter inserter,
      RevCommit base,
      RevCommit head,
      PersonIdent committer)
      throws IOException {
    ObjectId tip = base;
    ObjectId tipTree = base.getTree();
    for (RevCommit commit : commits(repository, head, base)) {
      if (commit.getParentCount() > 1) {
        continue;
      }
      ThreeWayMerger merger =
          (ThreeWayMerger) MergeStrategy.RECURSIVE.newMerger(inserter, repository.getConfig());
      merger.setBase(commit.getParentCount() == 0 ? null : commit.getParent(0));
      if (!merger.merge(tip, commit)) {
        return null;
      }
      ObjectId tree = merger.getResultTreeId();
      if (tree.equals(tipTree)) {
        continue;
      }
      tipTree = tree;
      // Only checking: go on from the tree, which the merger takes as well as a commit.
      tip =
          committer == null
              ? tree
              : commit(
                  inserter,
                  tree,
                  List.of(tip),
                  commit.getFullMessage(),
                  commit.getAuthorIdent(),
                  committer);
    }
    return tip;
  }

  private static ObjectId commit(
      ObjectInserter inserter,
      ObjectId tree,
      List<? extends ObjectId> parents,
      String message,
      PersonIdent author,
      PersonIdent committer)
      throws IOException {
    CommitBuilder commit = new CommitBuilder();
    commit.setTreeId(tree);
    commit.setParentIds(parents.toArray(ObjectId[]::new));
    commit.setMessage(message);
    commit.setAuthor(author);
    commit.setCommitter(committer);
    return inserter.insert(commit);
  }
}
