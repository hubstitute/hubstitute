package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.repo.Repo;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Workflow discovery (DESIGN.md §8): the {@code .github/workflows/*.yml} (and {@code .yaml}) files
 * on the default branch. Each file gets a row, and so a stable ID, the first time it's seen; a
 * workflow whose file is gone stays, as {@code deleted}.
 */
@Service
public class Workflows {

  static final String DIRECTORY = ".github/workflows/";

  private final WorkflowRepository workflows;
  private final GitStorage storage;

  public Workflows(WorkflowRepository workflows, GitStorage storage) {
    this.workflows = workflows;
    this.storage = storage;
  }

  /**
   * A workflow, and its file on the default branch.
   *
   * @param file {@code null} if the default branch has no such file (any more)
   */
  public record Known(Workflow workflow, WorkflowFile file) {

    public String name() {
      return file == null ? workflow.getPath() : file.name();
    }

    public boolean active() {
      return file != null;
    }
  }

  /** The repository's workflows, by ID, after taking in the default branch's. */
  @Transactional
  public List<Known> all(Repo repo) {
    Map<String, String> files = files(repo.getId(), null).orElse(Map.of());
    Map<String, Workflow> known = new LinkedHashMap<>();
    for (Workflow workflow : workflows.workflows(repo)) {
      known.put(workflow.getPath(), workflow);
    }
    for (String path : files.keySet()) {
      if (!known.containsKey(path)) {
        Workflow workflow = new Workflow(repo, path);
        workflows.save(workflow);
        known.put(path, workflow);
      }
    }
    List<Known> all = new ArrayList<>();
    for (Workflow workflow : known.values()) {
      String content = files.get(workflow.getPath());
      all.add(
          new Known(
              workflow, content == null ? null : WorkflowFile.parse(workflow.getPath(), content)));
    }
    all.sort((a, b) -> Long.compare(a.workflow().getId(), b.workflow().getId()));
    return all;
  }

  /**
   * The repository's workflow for this file, made if it had none: a file on another branch than the
   * default one becomes a workflow when a run is triggered from it, as on GitHub.
   */
  @Transactional
  public Workflow ensure(Repo repo, String path) {
    for (Workflow workflow : workflows.workflows(repo)) {
      if (workflow.getPath().equals(path)) {
        return workflow;
      }
    }
    Workflow workflow = new Workflow(repo, path);
    workflows.save(workflow);
    return workflow;
  }

  /** A workflow by its ID or its file name, as the API takes either; {@code 404} otherwise. */
  @Transactional
  public Known get(Repo repo, String idOrFileName) {
    return all(repo).stream()
        .filter(known ->
            known.workflow().getId().toString().equals(idOrFileName)
                || known.workflow().getFileName().equals(idOrFileName))
        .findFirst()
        .orElseThrow(ApiException::notFound);
  }

  /**
   * The workflow files at a commit (the default branch's tip if {@code null}), by path; empty for a
   * repository without commits.
   */
  public Optional<Map<String, String>> files(long repositoryId, String commitSha) {
    return storage.with(
        repositoryId,
        repository -> {
          ObjectId commit =
              commitSha == null
                  ? repository.resolve(Constants.HEAD)
                  : ObjectId.fromString(commitSha);
          if (commit == null) {
            return Optional.empty();
          }
          return Optional.of(files(repository, commit));
        });
  }

  private static Map<String, String> files(Repository repository, ObjectId commitId)
      throws IOException {
    Map<String, String> files = new LinkedHashMap<>();
    try (RevWalk walk = new RevWalk(repository)) {
      RevCommit commit = walk.parseCommit(commitId);
      try (TreeWalk directory =
          TreeWalk.forPath(
              repository, DIRECTORY.substring(0, DIRECTORY.length() - 1), commit.getTree())) {
        if (directory == null || !directory.getFileMode(0).equals(FileMode.TREE)) {
          return files;
        }
        try (TreeWalk walkFiles = new TreeWalk(repository)) {
          walkFiles.addTree(directory.getObjectId(0));
          while (walkFiles.next()) {
            String name = walkFiles.getNameString();
            if (walkFiles.getFileMode(0).getObjectType() == Constants.OBJ_BLOB
                && (name.endsWith(".yml") || name.endsWith(".yaml"))) {
              files.put(
                  DIRECTORY + name,
                  new String(
                      repository.open(walkFiles.getObjectId(0)).getBytes(),
                      StandardCharsets.UTF_8));
            }
          }
        }
      }
    }
    return files;
  }
}
