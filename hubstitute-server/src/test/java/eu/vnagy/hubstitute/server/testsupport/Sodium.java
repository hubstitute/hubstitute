package eu.vnagy.hubstitute.server.testsupport;

import com.goterl.lazysodium.LazySodiumJava;
import com.goterl.lazysodium.SodiumJava;
import com.goterl.lazysodium.interfaces.Box;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Encrypts Actions secrets as GitHub's clients do: a libsodium sealed box for the repository's or
 * organisation's public key, Base64. This is libsodium itself (through lazysodium), not
 * hubstitute's implementation, so tests check that the two agree.
 */
public final class Sodium {

  private static final LazySodiumJava SODIUM = new LazySodiumJava(new SodiumJava());

  private Sodium() {}

  /** {@code value}, sealed for the Base64 public key {@code key}. */
  public static String seal(String key, String value) {
    byte[] message = value.getBytes(StandardCharsets.UTF_8);
    byte[] sealed = new byte[Box.SEALBYTES + message.length];
    if (!SODIUM.cryptoBoxSeal(sealed, message, message.length, Base64.getDecoder().decode(key))) {
      throw new IllegalStateException("libsodium couldn't seal the value");
    }
    return Base64.getEncoder().encodeToString(sealed);
  }
}
