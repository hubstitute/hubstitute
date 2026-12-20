package eu.vnagy.hubstitute.server.ui;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.assertions.LocatorAssertions;
import com.microsoft.playwright.assertions.PageAssertions;
import com.microsoft.playwright.assertions.PlaywrightAssertions;
import com.microsoft.playwright.options.AriaRole;
import eu.vnagy.hubstitute.server.HubstituteApplication;
import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.ResponseValidationExtension;
import eu.vnagy.hubstitute.server.testsupport.TestInfrastructure;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base class of the web UI's tests (DESIGN.md §10): the real application with a real Keycloak,
 * driven by a real Chromium (Playwright), which logs in on Keycloak's login page. Every response
 * the UI gets from the API is validated against the GitHub description, as in the other tests.
 */
@SpringBootTest(classes = HubstituteApplication.class, webEnvironment = WebEnvironment.DEFINED_PORT)
@Import(TestInfrastructure.class)
@ExtendWith(ResponseValidationExtension.class)
abstract class UiTest {

  static {
    PlaywrightAssertions.setDefaultAssertionTimeout(15_000);
  }

  protected BrowserContext context;
  protected Page page;

  @DynamicPropertySource
  static void hubstituteProperties(DynamicPropertyRegistry registry) {
    registry.add("server.port", () -> UiEnvironment.PORT);
    registry.add("hubstitute.external-url", UiEnvironment::uiOrigin);
    registry.add("hubstitute.auth.issuer-uri", UiEnvironment::issuer);
    registry.add("hubstitute.auth.jwk-set-uri", UiEnvironment::jwkSetUri);
    registry.add("hubstitute.data-dir", UiTest::dataDir);
  }

  @BeforeEach
  void openBrowser() {
    Browser browser = UiEnvironment.browser();
    context =
        browser.newContext(
            new Browser.NewContextOptions().setViewportSize(1280, 800).setLocale("en-US"));
    context.setDefaultTimeout(15_000);
    page = context.newPage();
    page.onConsoleMessage(message -> console.add(message.type() + ": " + message.text()));
  }

  /** What the page logged: in failure messages. */
  private final java.util.List<String> console = new java.util.concurrent.CopyOnWriteArrayList<>();

  @AfterEach
  void closeBrowser() {
    context.close();
  }

  /** The API, as the test JVM reaches it, for setting things up and checking on the UI. */
  protected static Api api() {
    return new Api("http://localhost:" + UiEnvironment.PORT);
  }

  protected static String[] bearer(KeycloakUsers.User user) {
    return new String[] {"Authorization", "Bearer " + user.accessToken()};
  }

  /** Opens a page of the UI, logs in as {@code user} on Keycloak's page, and waits for the UI. */
  protected void logIn(KeycloakUsers.User user, String path) {
    page.navigate(UiEnvironment.uiOrigin() + "/_hubstitute/ui/" + path);
    try {
      page.locator("#username").waitFor();
    } catch (com.microsoft.playwright.PlaywrightException e) {
      throw new AssertionError(
          "No login page at "
              + page.url()
              + ":\n"
              + page.locator("body").innerText()
              + "\nConsole:\n"
              + String.join("\n", console),
          e);
    }
    page.locator("#username").fill(user.username());
    page.locator("#password").fill(user.password());
    page.locator("#kc-login").click();
    expect(page.getByTestId("user-login")).containsText(user.username());
  }

  protected void logIn(KeycloakUsers.User user) {
    logIn(user, "");
  }

  protected Locator button(String name) {
    return page.getByRole(
        AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true));
  }

  protected Locator link(String name) {
    return page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName(name).setExact(true));
  }

  /** A form field, by its label: exactly, as labels contain each other ("Content"). */
  protected Locator field(String label) {
    return page.getByLabel(label, new Page.GetByLabelOptions().setExact(true));
  }

  protected Locator heading(String name) {
    return page.getByRole(AriaRole.HEADING, new Page.GetByRoleOptions().setName(name));
  }

  protected static LocatorAssertions expect(Locator locator) {
    return PlaywrightAssertions.assertThat(locator);
  }

  protected static PageAssertions expect(Page page) {
    return PlaywrightAssertions.assertThat(page);
  }

  private static String dataDir() {
    try {
      return Files.createTempDirectory("hubstitute-ui-data-").toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
