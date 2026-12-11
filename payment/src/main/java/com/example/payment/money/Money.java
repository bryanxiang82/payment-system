package com.example.payment.money;

import java.math.BigDecimal;
import java.util.Locale;

public record Money(long amountMinor, String currency) {

  public static Money parse(String amountText, String currencyText) {
    if (amountText == null || currencyText == null) {
      throw new InvalidMoneyException("amount and currency are required");
    }
    String amount = amountText.trim();
    String currency = currencyText.trim().toUpperCase(Locale.ROOT);
    if (!currency.matches("[A-Z]{3}")) {
      throw new InvalidMoneyException("currency must be a 3-letter ISO code");
    }
    if (!amount.matches("\\d{1,12}(\\.\\d{1,2})?")) {
      throw new InvalidMoneyException("amount must be a positive decimal with at most 2 fraction digits");
    }
    long minor = new BigDecimal(amount).setScale(2).movePointRight(2).longValueExact();
    if (minor <= 0) {
      throw new InvalidMoneyException("amount must be greater than zero");
    }
    if (minor > 1_000_000_000_00L) {
      throw new InvalidMoneyException("amount exceeds the allowed maximum");
    }
    return new Money(minor, currency);
  }

  public String format() {
    long major = amountMinor / 100;
    long fraction = amountMinor % 100;
    return major + "." + (fraction < 10 ? "0" : "") + fraction;
  }

  public static final class InvalidMoneyException extends RuntimeException {
    public InvalidMoneyException(String message) {
      super(message);
    }
  }
}
