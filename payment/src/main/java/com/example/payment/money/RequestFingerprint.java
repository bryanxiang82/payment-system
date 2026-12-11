package com.example.payment.money;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

public final class RequestFingerprint {

  private RequestFingerprint() {
  }

  public static String of(UUID fromAccountId, UUID toAccountId, long amountMinor, String currency) {
    String canonical = fromAccountId + "|" + toAccountId + "|" + amountMinor + "|" + currency;
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest(canonical.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    }
    catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is required", ex);
    }
  }
}
