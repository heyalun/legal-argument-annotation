package cn.edu.nju.legalargument.platform.kernel;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * 账号密码加盐哈希（v1.29，FR-F14-09、设计 §8.4.1）：PBKDF2-HMAC-SHA256、随机 16 字节盐、
 * 120000 次迭代、256 位输出，编码 {@code pbkdf2_sha256$<iterations>$<base64salt>$<base64hash>}。
 * 明文口令只在创建/重置请求中出现，不落库、不进响应、审计或回执。
 */
public final class PasswordHasher {

  public static final String ALGORITHM = "PBKDF2WithHmacSHA256";
  public static final String PREFIX = "pbkdf2_sha256";
  public static final int ITERATIONS = 120000;
  public static final int SALT_BYTES = 16;
  public static final int KEY_BITS = 256;
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Base64.Encoder ENCODER = Base64.getEncoder();
  private static final Base64.Decoder DECODER = Base64.getDecoder();

  private PasswordHasher() {}

  public static String hash(String password) {
    byte[] salt = new byte[SALT_BYTES];
    RANDOM.nextBytes(salt);
    byte[] derived = derive(password, salt, ITERATIONS, KEY_BITS);
    return PREFIX
        + "$"
        + ITERATIONS
        + "$"
        + ENCODER.encodeToString(salt)
        + "$"
        + ENCODER.encodeToString(derived);
  }

  public static boolean matches(String password, String encoded) {
    if (password == null || encoded == null) {
      return false;
    }
    String[] parts = encoded.split("\\$");
    if (parts.length != 4 || !PREFIX.equals(parts[0])) {
      return false;
    }
    int iterations;
    byte[] salt;
    byte[] expected;
    try {
      iterations = Integer.parseInt(parts[1]);
      salt = DECODER.decode(parts[2]);
      expected = DECODER.decode(parts[3]);
    } catch (IllegalArgumentException e) {
      return false;
    }
    if (iterations <= 0 || salt.length == 0 || expected.length == 0) {
      return false;
    }
    byte[] actual = derive(password, salt, iterations, expected.length * 8);
    return MessageDigest.isEqual(expected, actual);
  }

  private static byte[] derive(String password, byte[] salt, int iterations, int bits) {
    try {
      KeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, bits);
      return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
    } catch (Exception e) {
      throw new IllegalStateException("密码哈希计算失败", e);
    }
  }
}
