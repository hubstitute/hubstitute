package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.git.RefChange;
import eu.vnagy.hubstitute.core.git.RefsUpdated;
import eu.vnagy.hubstitute.core.repo.GitIdentities;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoRepository;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.util.io.DisabledOutputStream;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The {@code push} trigger (DESIGN.md §8): pushed branches and tags run the workflows of the pushed
 * commit whose filters match, with GitHub's push payload. Deletions run nothing, and neither does
 * what a workflow's {@code GITHUB_TOKEN} pushes.
 */
@Component
class PushTriggers {

  /** GitHub's webhook payloads list at most 20 commits. */
  private static final int MAX_COMMITS = 20;

  private static final String ZERO = ObjectId.zeroId().name();

  private final WorkflowRuns runs;
  private final RepoRepository repos;
  private final GitStorage storage;
  private final ApiUrls urls;
  private final JsonMapper json;

  PushTriggers(
      WorkflowRuns runs, RepoRepository repos, GitStorage storage, ApiUrls urls, JsonMapper json) {
    this.runs = runs;
    this.repos = repos;
    this.storage = storage;
    this.urls = urls;
    this.json = json;
  }

  @EventListener
  void on(RefsUpdated event) {
    AuthenticatedAccount caller = event.caller();
    if (caller == null || caller.repositoryId() != null) {
      return;
    }
    Repo repo = repos.findById(event.repositoryId()).orElse(null);
    if (repo == null) {
      return;
    }
    for (RefChange change : event.changes()) {
      boolean branch = change.ref().startsWith(Constants.R_HEADS);
      if (change.after() == null || !(branch || change.ref().startsWith(Constants.R_TAGS))) {
        continue;
      }
      Pushed pushed = pushed(repo, change);
      runs.triggerAt(
          repo,
          "push",
          null,
          null,
          caller.id(),
          payload(repo, change, pushed, caller),
          new WorkflowRuns.RunHead(
              change.ref(), Repository.shortenRefName(change.ref()), pushed.commit()),
          config -> WorkflowFilters.push(config, change.ref(), pushed::files),
          null);
    }
  }

  /**
   * What a push brought.
   *
   * @param commit the pushed commit (a tag's target)
   * @param commits the new commits, oldest first, at most {@link #MAX_COMMITS} (the newest)
   * @param files the files the push changed
   */
  private record Pushed(String commit, List<Commit> commits, List<String> files, boolean forced) {}

  private record Commit(
      RevCommit commit, List<String> added, List<String> removed, List<String> modified) {}

  /**
   * For an update, the commits and changes from where the ref was; for a new ref, those no other
   * branch has.
   */
  private Pushed pushed(Repo repo, RefChange change) {
    return storage.with(
        repo.getId(),
        repository -> {
          try (RevWalk walk = new RevWalk(repository)) {
            RevCommit after = walk.parseCommit(ObjectId.fromString(change.after()));
            RevCommit before = change.before() == null ? null : parse(walk, change.before());
            boolean forced = before != null && !walk.isMergedInto(before, after);
            walk.reset();
            walk.sort(RevSort.TOPO, true);
            walk.sort(RevSort.REVERSE, true);
            walk.markStart(after);
            if (before != null) {
              walk.markUninteresting(before);
            } else {
              for (Ref other : repository.getRefDatabase().getRefsByPrefix(Constants.R_HEADS)) {
                if (!other.getName().equals(change.ref()) && other.getObjectId() != null) {
                  walk.markUninteresting(walk.parseCommit(other.getObjectId()));
                }
              }
            }
            List<RevCommit> found = new ArrayList<>();
            walk.forEach(found::add);
            List<Commit> commits = new ArrayList<>();
            Set<String> files = new LinkedHashSet<>();
            for (RevCommit commit :
                found.subList(Math.max(0, found.size() - MAX_COMMITS), found.size())) {
              commits.add(commit(repository, commit));
            }
            if (before != null) {
              files.addAll(
                  diff(repository, before, after).stream().map(PushTriggers::path).toList());
            } else {
              for (RevCommit commit : found) {
                Commit changes = commit(repository, commit);
                files.addAll(changes.added());
                files.addAll(changes.removed());
                files.addAll(changes.modified());
              }
            }
            return new Pushed(after.name(), commits, List.copyOf(files), forced);
          }
        });
  }

  private static RevCommit parse(RevWalk walk, String sha) {
    try {
      return walk.parseCommit(ObjectId.fromString(sha));
    } catch (IOException e) {
      return null;
    }
  }

  /** A commit's changes against its first parent (or nothing, for a root commit). */
  private static Commit commit(Repository repository, RevCommit commit) throws IOException {
    List<String> added = new ArrayList<>();
    List<String> removed = new ArrayList<>();
    List<String> modified = new ArrayList<>();
    RevCommit parent = commit.getParentCount() == 0 ? null : commit.getParent(0);
    for (DiffEntry entry : diff(repository, parent, commit)) {
      switch (entry.getChangeType()) {
        case ADD, COPY -> added.add(entry.getNewPath());
        case DELETE -> removed.add(entry.getOldPath());
        case RENAME -> {
          removed.add(entry.getOldPath());
          added.add(entry.getNewPath());
        }
        case MODIFY -> modified.add(entry.getNewPath());
      }
    }
    return new Commit(commit, added, removed, modified);
  }

  private static List<DiffEntry> diff(Repository repository, RevCommit from, RevCommit to)
      throws IOException {
    try (DiffFormatter diff = new DiffFormatter(DisabledOutputStream.INSTANCE);
        RevWalk walk = new RevWalk(repository)) {
      diff.setRepository(repository);
      RevCommit target = walk.parseCommit(to);
      if (from == null) {
        CanonicalTreeParser tree = new CanonicalTreeParser();
        try (var reader = repository.newObjectReader()) {
          tree.reset(reader, target.getTree());
          return diff.scan(new EmptyTreeIterator(), tree);
        }
      }
      return diff.scan(walk.parseCommit(from).getTree(), target.getTree());
    }
  }

  private static String path(DiffEntry entry) {
    return entry.getChangeType() == DiffEntry.ChangeType.DELETE
        ? entry.getOldPath()
        : entry.getNewPath();
  }

  /** GitHub's push payload, without {@code repository} and {@code sender}. */
  private ObjectNode payload(
      Repo repo, RefChange change, Pushed pushed, AuthenticatedAccount caller) {
    String html = urls.htmlUri("/" + repo.getFullName()).toString();
    ObjectNode payload = json.createObjectNode();
    payload.put("ref", change.ref());
    payload.put("before", change.before() == null ? ZERO : change.before());
    payload.put("after", change.after());
    payload.put("created", change.before() == null);
    payload.put("deleted", false);
    payload.put("forced", pushed.forced());
    payload.putNull("base_ref");
    payload.put(
        "compare",
        change.before() == null
            ? html + "/commit/" + change.after()
            : html
                + "/compare/"
                + change.before().substring(0, 12)
                + "..."
                + change.after().substring(0, 12));
    ArrayNode commits = payload.putArray("commits");
    pushed.commits().forEach(commit -> commits.add(commit(html, commit)));
    if (pushed.commits().isEmpty()) {
      payload.putNull("head_commit");
    } else {
      payload.set("head_commit", commit(html, pushed.commits().getLast()));
    }
    ObjectNode pusher = payload.putObject("pusher");
    pusher.put("name", caller.login());
    pusher.put("email", GitIdentities.noreplyEmail(caller.login()));
    return payload;
  }

  private ObjectNode commit(String html, Commit commit) {
    RevCommit c = commit.commit();
    ObjectNode node = json.createObjectNode();
    node.put("id", c.name());
    node.put("tree_id", c.getTree().name());
    node.put("distinct", true);
    node.put("message", c.getFullMessage());
    PersonIdent committer = c.getCommitterIdent();
    node.put(
        "timestamp",
        Instant.ofEpochSecond(c.getCommitTime())
            .atOffset(
                committer.getZoneOffset() == null ? ZoneOffset.UTC : committer.getZoneOffset())
            .toString());
    node.put("url", html + "/commit/" + c.name());
    node.set("author", person(c.getAuthorIdent()));
    node.set("committer", person(committer));
    node.set("added", json.valueToTree(commit.added()));
    node.set("removed", json.valueToTree(commit.removed()));
    node.set("modified", json.valueToTree(commit.modified()));
    return node;
  }

  private ObjectNode person(PersonIdent ident) {
    ObjectNode node = json.createObjectNode();
    node.put("name", ident.getName());
    node.put("email", ident.getEmailAddress());
    return node;
  }
}
