package eu.vnagy.hubstitute.core.app;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The admin API for GitHub Apps (DESIGN.md §9): GitHub makes apps in its web UI, so hubstitute
 * registers and installs them here. Site admins only.
 */
@RestController
public class AppsAdminController {

  private final Apps apps;
  private final AppRepresentations representations;
  private final JsonMapper json;

  AppsAdminController(Apps apps, AppRepresentations representations, JsonMapper json) {
    this.apps = apps;
    this.representations = representations;
    this.json = json;
  }

  /**
   * Registers an app: its {@code integration}, and, if hubstitute made its key, the private key as
   * {@code pem}, as GitHub's manifest conversion answers it.
   */
  @PostMapping("/_hubstitute/apps")
  public ResponseEntity<JsonNode> register(@RequestBody(required = false) JsonNode body) {
    Apps.Registered registered = apps.register(body);
    ObjectNode app = json.valueToTree(representations.app(registered.app()));
    if (registered.pem() != null) {
      app.put("pem", registered.pem());
    }
    return ResponseEntity.status(HttpStatus.CREATED).body(app);
  }

  @PostMapping("/_hubstitute/apps/{slug}/installations")
  public ResponseEntity<ObjectNode> install(
      @PathVariable String slug, @RequestBody(required = false) JsonNode body) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(representations.installationJson(apps.install(slug, body)));
  }
}
