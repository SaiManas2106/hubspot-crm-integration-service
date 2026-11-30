package dev.saimanas.crm;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class Vault {
  private final SecretKeySpec key;
  private final SecureRandom random = new SecureRandom();

  Vault(@Value("${app.encryption-key}") String value) {
    byte[] raw = Base64.getDecoder().decode(value);
    if (raw.length != 32)
      throw new IllegalArgumentException("Encryption key must be 32 bytes, base64 encoded");
    key = new SecretKeySpec(raw, "AES");
  }

  String encrypt(String tenant, String value) {
    try {
      byte[] iv = new byte[12];
      random.nextBytes(iv);
      var c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
      c.updateAAD(tenant.getBytes(StandardCharsets.UTF_8));
      byte[] data = c.doFinal(value.getBytes(StandardCharsets.UTF_8));
      byte[] out = new byte[iv.length + data.length];
      System.arraycopy(iv, 0, out, 0, iv.length);
      System.arraycopy(data, 0, out, iv.length, data.length);
      return Base64.getEncoder().encodeToString(out);
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Token encryption failed");
    }
  }

  String decrypt(String tenant, String value) {
    try {
      byte[] raw = Base64.getDecoder().decode(value);
      if (raw.length < 28) throw new GeneralSecurityException();
      var c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Arrays.copyOf(raw, 12)));
      c.updateAAD(tenant.getBytes(StandardCharsets.UTF_8));
      return new String(c.doFinal(Arrays.copyOfRange(raw, 12, raw.length)), StandardCharsets.UTF_8);
    } catch (Exception ex) {
      throw new IllegalStateException("Token authentication failed");
    }
  }
}
