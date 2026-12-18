package eu.vnagy.hubstitute.core.api;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * GitHub's {@code node_id}: an opaque, stable ID derived from a type and an ID. hubstitute uses
 * GitHub's legacy format (observed): Base64 of the type name's length, a colon, the type name and
 * the ID, e.g. {@code "04:User42"} or {@code "010:Repository7"}.
 */
public final class NodeIds {

  private NodeIds() {}

  public static String of(String typeName, Object id) {
    String raw = "%02d:%s%s".formatted(typeName.length(), typeName, id);
    return Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }
}
