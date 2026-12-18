package eu.vnagy.hubstitute.server.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/** Fails a test when any response it caused doesn't match the GitHub description. */
public class ResponseValidationExtension implements BeforeEachCallback, AfterEachCallback {

  @Override
  public void beforeEach(ExtensionContext context) {
    SpecConformance.drainViolations();
  }

  @Override
  public void afterEach(ExtensionContext context) {
    assertThat(SpecConformance.drainViolations())
        .as("responses that don't match the GitHub OpenAPI description")
        .isEmpty();
  }
}
