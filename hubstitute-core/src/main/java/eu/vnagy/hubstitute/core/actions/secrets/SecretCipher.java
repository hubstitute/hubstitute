package eu.vnagy.hubstitute.core.actions.secrets;

import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Encrypts what the database keeps of Actions secrets, and the private keys clients encrypt them
 * for (DESIGN.md §8): AES-256-GCM, with {@code hubstitute.actions.secret-key}, or a key generated
 * into the data directory the first time one is needed.
 */
@Component
class SecretCipher {

  private static final int KEY_BYTES = 32;
  private static final int IV_BYTES = 12;
  private static final int TAG_BITS = 128;

  private final SecureRandom random = new SecureRandom();
  private final HubstituteProperties properties;
  private volatile SecretKeySpec key;

  SecretCipher(HubstituteProperties properties) {
    this.properties = properties;
  }

  /** Base64 of the IV and the ciphertext. */
  String encrypt(byte[] plaintext) {
    byte[] iv = new byte[IV_BYTES];
    random.nextBytes(iv);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, iv));
      byte[] encrypted = cipher.doFinal(plaintext);
      byte[] stored = Arrays.copyOf(iv, IV_BYTES + encrypted.length);
      System.arraycopy(encrypted, 0, stored, IV_BYTES, encrypted.length);
      return Base64.getEncoder().encodeToString(stored);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Can't encrypt", e);
    }
  }

  byte[] decrypt(String stored) {
    byte[] bytes = Base64.getDecoder().decode(stored);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES));
      return cipher.doFinal(bytes, IV_BYTES, bytes.length - IV_BYTES);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(
          "Can't decrypt a secret: was hubstitute.actions.secret-key changed?", e);
    }
  }

  private SecretKeySpec key() {
    SecretKeySpec known = key;
    if (known == null) {
      synchronized (this) {
        if (key == null) {
          key = new SecretKeySpec(loadKey(), "AES");
        }
        known = key;
      }
    }
    return known;
  }

  private byte[] loadKey() {
    String configured = properties.actions().secretKey();
    byte[] bytes;
    if (configured != null && !configured.isBlank()) {
      bytes = Base64.getDecoder().decode(configured.strip());
    } else {
      bytes = keyFile(properties.dataDir().resolve("secret.key"));
    }
    if (bytes.length != KEY_BYTES) {
      throw new IllegalStateException(
          "hubstitute.actions.secret-key must be " + KEY_BYTES + " bytes, Base64");
    }
    return bytes;
  }

  /** The key in the file, made first if there's none. */
  private byte[] keyFile(Path file) {
    try {
      if (!Files.exists(file)) {
        byte[] fresh = new byte[KEY_BYTES];
        random.nextBytes(fresh);
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.createFile(
            file,
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(file, Base64.getEncoder().encodeToString(fresh));
      }
      return Base64.getDecoder().decode(Files.readString(file, StandardCharsets.US_ASCII).strip());
    } catch (IOException e) {
      throw new UncheckedIOException("Can't read or create the secret key " + file, e);
    }
  }
}
