package eu.vnagy.hubstitute.core.git;

/**
 * A ref that moved: created, updated or deleted.
 *
 * @param ref the full name, e.g. {@code refs/heads/main}
 * @param before where it pointed; {@code null} if it was created
 * @param after where it points; {@code null} if it was deleted
 */
public record RefChange(String ref, String before, String after) {}
