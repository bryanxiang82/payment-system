package com.example.payment.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.example.payment.money.Money.InvalidMoneyException;

class MoneyTest {

  @Test
  void parsesDecimalAmountsIntoMinorUnits() {
    assertThat(Money.parse("10.50", "usd")).isEqualTo(new Money(1050, "USD"));
    assertThat(Money.parse("10.5", "USD").amountMinor()).isEqualTo(1050);
    assertThat(Money.parse("10", "USD").format()).isEqualTo("10.00");
    assertThat(Money.parse("0.01", "USD").amountMinor()).isEqualTo(1);
  }

  @Test
  void rejectsAmountsThatCannotBePostedExactly() {
    assertThatThrownBy(() -> Money.parse("0", "USD")).isInstanceOf(InvalidMoneyException.class);
    assertThatThrownBy(() -> Money.parse("0.00", "USD")).isInstanceOf(InvalidMoneyException.class);
    assertThatThrownBy(() -> Money.parse("10.555", "USD")).isInstanceOf(InvalidMoneyException.class);
    assertThatThrownBy(() -> Money.parse("-1.00", "USD")).isInstanceOf(InvalidMoneyException.class);
    assertThatThrownBy(() -> Money.parse("1e2", "USD")).isInstanceOf(InvalidMoneyException.class);
    assertThatThrownBy(() -> Money.parse("10.00", "US")).isInstanceOf(InvalidMoneyException.class);
  }
}
