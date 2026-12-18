package eu.vnagy.hubstitute.core.repo;

import eu.vnagy.hubstitute.core.git.GitStorage;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * At startup, before hubstitute takes requests: deletes the git directories of repositories that
 * don't exist (DESIGN.md §6). Such directories are left behind when a directory couldn't be deleted
 * after its row was, or when hubstitute stopped half-way through creating a repository.
 */
@Component
public class RepositorySweep implements InitializingBean {

  private static final Logger log = LoggerFactory.getLogger(RepositorySweep.class);

  private final GitStorage git;
  private final RepoRepository repos;

  public RepositorySweep(GitStorage git, RepoRepository repos) {
    this.git = git;
    this.repos = repos;
  }

  @Override
  public void afterPropertiesSet() {
    List<Long> orphans = git.sweep(repos::existingIds);
    if (!orphans.isEmpty()) {
      log.info("Deleted the directories of repositories that don't exist: {}", orphans);
    }
  }
}
