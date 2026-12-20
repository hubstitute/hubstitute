package eu.vnagy.hubstitute.core.actions.secrets;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Optional;
import org.bouncycastle.crypto.digests.Blake2bDigest;
import org.bouncycastle.crypto.engines.XSalsa20Engine;
import org.bouncycastle.crypto.macs.Poly1305;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.params.ParametersWithIV;
import org.bouncycastle.math.ec.rfc7748.X25519;

/**
 * libsodium's sealed boxes ({@code crypto_box_seal}), with which GitHub's clients encrypt Actions
 * secrets: an ephemeral X25519 public key, then {@code crypto_box} (X25519, HSalsa20,
 * XSalsa20-Poly1305) of the message for the recipient's key, with the nonce {@code
 * BLAKE2b(ephemeral public key ‖ recipient public key)}. Built from Bouncy Castle's primitives, as
 * libsodium's documentation describes the construction.
 */
final class SealedBox {

  static final int KEY_BYTES = 32;

  private static final int NONCE_BYTES = 24;
  private static final int MAC_BYTES = 16;
  private static final int SEAL_BYTES = KEY_BYTES + MAC_BYTES;

  private static final SecureRandom RANDOM = new SecureRandom();

  private SealedBox() {}

  /** A key pair. */
  record KeyPair(byte[] publicKey, byte[] privateKey) {}

  static KeyPair generate() {
    byte[] privateKey = new byte[KEY_BYTES];
    X25519.generatePrivateKey(RANDOM, privateKey);
    byte[] publicKey = new byte[KEY_BYTES];
    X25519.generatePublicKey(privateKey, 0, publicKey, 0);
    return new KeyPair(publicKey, privateKey);
  }

  /** Opens a sealed box; empty if it isn't one for this key pair, or was tampered with. */
  static Optional<byte[]> open(byte[] sealed, KeyPair recipient) {
    if (sealed.length < SEAL_BYTES) {
      return Optional.empty();
    }
    byte[] ephemeral = Arrays.copyOfRange(sealed, 0, KEY_BYTES);
    byte[] key = sharedKey(recipient.privateKey(), ephemeral);
    if (key == null) {
      return Optional.empty();
    }
    XSalsa20Engine cipher = cipher(key, nonce(ephemeral, recipient.publicKey()));
    byte[] macKey = new byte[KEY_BYTES];
    cipher.processBytes(new byte[KEY_BYTES], 0, KEY_BYTES, macKey, 0);
    byte[] mac = mac(macKey, sealed, SEAL_BYTES);
    if (!MessageDigest.isEqual(mac, Arrays.copyOfRange(sealed, KEY_BYTES, SEAL_BYTES))) {
      return Optional.empty();
    }
    byte[] message = new byte[sealed.length - SEAL_BYTES];
    cipher.processBytes(sealed, SEAL_BYTES, message.length, message, 0);
    return Optional.of(message);
  }

  private static XSalsa20Engine cipher(byte[] key, byte[] nonce) {
    XSalsa20Engine cipher = new XSalsa20Engine();
    cipher.init(true, new ParametersWithIV(new KeyParameter(key), nonce));
    return cipher;
  }

  private static byte[] mac(byte[] key, byte[] data, int offset) {
    Poly1305 poly1305 = new Poly1305();
    poly1305.init(new KeyParameter(key));
    poly1305.update(data, offset, data.length - offset);
    byte[] mac = new byte[MAC_BYTES];
    poly1305.doFinal(mac, 0);
    return mac;
  }

  /** {@code crypto_box_seal}'s nonce: BLAKE2b, 24 bytes, of both public keys. */
  private static byte[] nonce(byte[] ephemeralPublicKey, byte[] recipientPublicKey) {
    Blake2bDigest blake2b = new Blake2bDigest(NONCE_BYTES * 8);
    blake2b.update(ephemeralPublicKey, 0, KEY_BYTES);
    blake2b.update(recipientPublicKey, 0, KEY_BYTES);
    byte[] nonce = new byte[NONCE_BYTES];
    blake2b.doFinal(nonce, 0);
    return nonce;
  }

  /**
   * {@code crypto_box_beforenm}: HSalsa20 of the X25519 shared secret, with a zero input. {@code
   * null} for a public key that gives no shared secret (a low-order point).
   */
  private static byte[] sharedKey(byte[] privateKey, byte[] publicKey) {
    byte[] shared = new byte[KEY_BYTES];
    if (!X25519.calculateAgreement(privateKey, 0, publicKey, 0, shared, 0)) {
      return null;
    }
    return hsalsa20(shared, new byte[16]);
  }

  /** HSalsa20: Salsa20's 20 rounds, without the final addition, keeping 8 of its 16 words. */
  static byte[] hsalsa20(byte[] key, byte[] input) {
    int[] x = new int[16];
    x[0] = 0x61707865;
    x[5] = 0x3320646e;
    x[10] = 0x79622d32;
    x[15] = 0x6b206574;
    for (int i = 0; i < 4; i++) {
      x[1 + i] = littleEndian(key, i * 4);
      x[11 + i] = littleEndian(key, 16 + i * 4);
      x[6 + i] = littleEndian(input, i * 4);
    }
    for (int round = 0; round < 20; round += 2) {
      // Columns, then rows.
      quarterRound(x, 0, 4, 8, 12);
      quarterRound(x, 5, 9, 13, 1);
      quarterRound(x, 10, 14, 2, 6);
      quarterRound(x, 15, 3, 7, 11);
      quarterRound(x, 0, 1, 2, 3);
      quarterRound(x, 5, 6, 7, 4);
      quarterRound(x, 10, 11, 8, 9);
      quarterRound(x, 15, 12, 13, 14);
    }
    byte[] out = new byte[KEY_BYTES];
    int[] words = {0, 5, 10, 15, 6, 7, 8, 9};
    for (int i = 0; i < words.length; i++) {
      int w = x[words[i]];
      out[i * 4] = (byte) w;
      out[i * 4 + 1] = (byte) (w >>> 8);
      out[i * 4 + 2] = (byte) (w >>> 16);
      out[i * 4 + 3] = (byte) (w >>> 24);
    }
    return out;
  }

  private static void quarterRound(int[] x, int a, int b, int c, int d) {
    x[b] ^= Integer.rotateLeft(x[a] + x[d], 7);
    x[c] ^= Integer.rotateLeft(x[b] + x[a], 9);
    x[d] ^= Integer.rotateLeft(x[c] + x[b], 13);
    x[a] ^= Integer.rotateLeft(x[d] + x[c], 18);
  }

  private static int littleEndian(byte[] bytes, int offset) {
    return (bytes[offset] & 0xff)
        | (bytes[offset + 1] & 0xff) << 8
        | (bytes[offset + 2] & 0xff) << 16
        | (bytes[offset + 3] & 0xff) << 24;
  }
}
