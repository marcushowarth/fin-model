package eu.howarth.fin.planning;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Optional;

/** A dated change to an investment. */
public sealed interface InvestmentChange {

    YearMonth date();

    /**
     * Sell part of the pot, either a fixed amount or a percentage of it (exactly one).
     * The proceeds go to the cash position, or to the investment named by {@code target}.
     */
    record Sale(YearMonth date, Optional<BigDecimal> amount, Optional<BigDecimal> percent,
                Optional<String> target) implements InvestmentChange {
        public Sale {
            if (amount.isPresent() == percent.isPresent()) {
                throw new IllegalArgumentException("A sale needs an amount or a percentage, not both and not neither");
            }
        }

        public static Sale ofAmount(YearMonth date, BigDecimal amount) {
            return new Sale(date, Optional.of(amount), Optional.empty(), Optional.empty());
        }
    }

    /** From the date, the monthly drawdown is this amount. */
    record DrawdownChange(YearMonth date, BigDecimal monthlyDrawdown) implements InvestmentChange {}
}
