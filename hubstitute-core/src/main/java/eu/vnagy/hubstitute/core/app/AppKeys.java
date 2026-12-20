package eu.vnagy.hubstitute.core.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;

/** An app's keys: RSA, as GitHub's. GitHub hands out private keys as PKCS#1 PEM. */
final class AppKeys {

  private AppKeys() {}

  /** A new key pair. */
  static KeyPair generate() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The private key as GitHub hands it out: PKCS#1, {@code BEGIN RSA PRIVATE KEY}. */
  static String pkcs1Pem(KeyPair keys) {
    try {
      byte[] pkcs1 =
          PrivateKeyInfo.getInstance(keys.getPrivate().getEncoded())
              .parsePrivateKey()
              .toASN1Primitive()
              .getEncoded();
      return pem("RSA PRIVATE KEY", pkcs1);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The public key, as kept: X.509 DER, in Base64. */
  static String stored(java.security.PublicKey key) {
    return Base64.getEncoder().encodeToString(key.getEncoded());
  }

  /**
   * A {@code BEGIN PUBLIC KEY} PEM, as kept; {@code null} if it isn't an RSA public key of at least
   * 2048 bits.
   */
  static String parsePublicPem(String pem) {
    String base64 = pem.replaceAll("-----(BEGIN|END) PUBLIC KEY-----", "").replaceAll("\\s", "");
    try {
      byte[] der = Base64.getDecoder().decode(base64);
      if (KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der))
              instanceof RSAPublicKey rsa
          && rsa.getModulus().bitLength() >= 2048) {
        return base64;
      }
      return null;
    } catch (IllegalArgumentException | GeneralSecurityException e) {
      return null;
    }
  }

  /** A kept public key. */
  static RSAPublicKey publicKey(String stored) {
    try {
      return (RSAPublicKey)
          KeyFactory.getInstance("RSA")
              .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(stored)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String pem(String type, byte[] der) {
    return "-----BEGIN "
        + type
        + "-----\n"
        + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der)
        + "\n-----END "
        + type
        + "-----\n";
  }
}
