package eu.vnagy.hubstitute.core.token;

import static eu.vnagy.hubstitute.core.account.UserRepresentations.timestamp;

import eu.vnagy.hubstitute.core.account.UserRepresentations;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.github.model.ghes.Authorization;
import eu.vnagy.hubstitute.core.github.model.ghes.AuthorizationApp;
import java.net.URI;
import org.springframework.stereotype.Component;

/**
 * GitHub's {@code authorization}: a token and what describes it.
 *
 * <p>hubstitute has no OAuth apps. Every token belongs to the same pseudo-app: client ID {@code
 * 00000000000000000000}, named after the token's note, like GitHub's personal tokens.
 */
@Component
public class AuthorizationRepresentations {

  static final String CLIENT_ID = "00000000000000000000";

  private final ApiUrls urls;
  private final UserRepresentations users;

  public AuthorizationRepresentations(ApiUrls urls, UserRepresentations users) {
    this.urls = urls;
    this.users = users;
  }

  /** The authorization as it's created: with the token, which is never shown again. */
  public Authorization created(Tokens.CreatedToken created) {
    AccessToken token = created.token();
    return new Authorization(
        token.getId(),
        urls.apiUri("/authorizations/" + token.getId()),
        token.getScopes(),
        created.secret(),
        token.getTokenLastEight(),
        token.getTokenHash(),
        new AuthorizationApp(
            CLIENT_ID, token.getNote() == null ? "hubstitute" : token.getNote(), urls.htmlUri("/")),
        token.getNote(),
        token.getNoteUrl() == null ? null : URI.create(token.getNoteUrl()),
        timestamp(token.getUpdatedAt()),
        timestamp(token.getCreatedAt()),
        token.getFingerprint(),
        users.ghesNullableSimpleUser(token.getAccount()),
        null,
        null);
  }
}
