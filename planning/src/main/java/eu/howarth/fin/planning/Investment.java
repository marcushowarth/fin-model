package eu.howarth.fin.planning;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;

public record Investment(
        String name,
        String description,
        YearMonth start,
        BigDecimal startValue,
        BigDecimal annualGrowthRate,
        Optional<YearMonth> contributionStart,
        Optional<BigDecimal> monthlyContribution,
        BigDecimal contributionGrowthRate,
        Optional<YearMonth> contributionEnd,
        Optional<YearMonth> drawdownStart,
        Optional<BigDecimal> monthlyDrawdown,
        BigDecimal drawdownGrowthRate,
        List<InvestmentChange> changes
) implements FinancialItem {

    public Investment {
        changes = List.copyOf(changes);
    }

    public Investment(String name, String description, YearMonth start, BigDecimal startValue,
                      BigDecimal annualGrowthRate, Optional<YearMonth> contributionStart,
                      Optional<BigDecimal> monthlyContribution, BigDecimal contributionGrowthRate,
                      Optional<YearMonth> contributionEnd, Optional<YearMonth> drawdownStart,
                      Optional<BigDecimal> monthlyDrawdown, BigDecimal drawdownGrowthRate) {
        this(name, description, start, startValue, annualGrowthRate, contributionStart, monthlyContribution,
                contributionGrowthRate, contributionEnd, drawdownStart, monthlyDrawdown, drawdownGrowthRate, List.of());
    }

    public Investment withChanges(InvestmentChange... changes) {
        return new Investment(name, description, start, startValue, annualGrowthRate, contributionStart,
                monthlyContribution, contributionGrowthRate, contributionEnd, drawdownStart, monthlyDrawdown,
                drawdownGrowthRate, List.of(changes));
    }

    @Override
    public NavigableMap<YearMonth, BigDecimal> positions(YearMonth from, YearMonth to) {
        NavigableMap<YearMonth, BigDecimal> result = new TreeMap<>();
        iterate(from, to, Map.of(), new HashMap<>(), (month, pot, flow) -> result.put(month, pot));
        return result;
    }

    /** The result of one run: what the investment holds, what it pays to cash, and what it sells into other items. */
    record Run(NavigableMap<YearMonth, BigDecimal> positions,
               NavigableMap<YearMonth, BigDecimal> flows,
               Map<String, NavigableMap<YearMonth, BigDecimal>> transfers) {}

    /** Runs with deposits arriving from other items (month to amount). Used by FinancialModel. */
    Run simulate(YearMonth from, YearMonth to, Map<YearMonth, BigDecimal> deposits) {
        NavigableMap<YearMonth, BigDecimal> positions = new TreeMap<>();
        NavigableMap<YearMonth, BigDecimal> flows = new TreeMap<>();
        Map<String, NavigableMap<YearMonth, BigDecimal>> transfers = new HashMap<>();
        iterate(from, to, deposits, transfers, (month, pot, flow) -> {
            positions.put(month, pot);
            if (flow.signum() != 0) flows.put(month, flow);
        });
        return new Run(positions, flows, transfers);
    }

    /** Names of the investments this one sells into. */
    java.util.Set<String> transferTargets() {
        return changes.stream()
                .filter(c -> c instanceof InvestmentChange.Sale)
                .flatMap(c -> ((InvestmentChange.Sale) c).target().stream())
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
    }

    @Override
    public NavigableMap<YearMonth, BigDecimal> flows(YearMonth from, YearMonth to) {
        if (drawdownStart.isEmpty() && monthlyContribution.isEmpty() && changes.isEmpty()) return new TreeMap<>();
        NavigableMap<YearMonth, BigDecimal> result = new TreeMap<>();
        iterate(from, to, Map.of(), new HashMap<>(), (month, pot, flow) -> {
            if (flow.compareTo(BigDecimal.ZERO) != 0) result.put(month, flow);
        });
        return result;
    }

    private void iterate(YearMonth from, YearMonth to, Map<YearMonth, BigDecimal> deposits,
                         Map<String, NavigableMap<YearMonth, BigDecimal>> transfers, PotConsumer consumer) {
        if (start.isAfter(to)) return;

        BigDecimal potFactor = BigDecimal.valueOf(Math.pow(1 + annualGrowthRate.doubleValue(), 1.0 / 12));
        BigDecimal contributionFactor = BigDecimal.valueOf(Math.pow(1 + contributionGrowthRate.doubleValue(), 1.0 / 12));
        BigDecimal drawdownFactor = BigDecimal.valueOf(Math.pow(1 + drawdownGrowthRate.doubleValue(), 1.0 / 12));
        // Money that arrives before the investment starts is part of what it starts with.
        BigDecimal pot = startValue.add(deposits.entrySet().stream()
                .filter(e -> e.getKey().isBefore(start)).map(Map.Entry::getValue)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        BigDecimal contribution = monthlyContribution.orElse(BigDecimal.ZERO);
        BigDecimal drawdown = monthlyDrawdown.orElse(BigDecimal.ZERO);
        YearMonth effectiveContributionStart = contributionStart.orElse(start);
        YearMonth current = start;
        List<InvestmentChange.DrawdownChange> pendingChanges = changes.stream()
                .filter(c -> c instanceof InvestmentChange.DrawdownChange)
                .map(c -> (InvestmentChange.DrawdownChange) c)
                .sorted(java.util.Comparator.comparing(InvestmentChange::date))
                .collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new));
        boolean drawdownBegun = false;
        boolean drawdownStopped = false;

        while (!current.isAfter(to)) {
            if (pot.signum() <= 0) {
                // Empty: carry on only if more money is still to arrive.
                YearMonth now = current;
                var next = deposits.keySet().stream().filter(m -> !m.isBefore(now) && !m.isBefore(start))
                        .min(java.util.Comparator.naturalOrder());
                if (next.isEmpty() || next.get().isAfter(to)) break;
                current = next.get();
            }
            // Position recorded before this month's growth/contribution/drawdown — opening balance
            BigDecimal positionThisMonth = pot;

            pot = pot.multiply(potFactor, MathContext.DECIMAL64);

            // Sales come first in a month, after growth: a percentage is of the grown pot.
            BigDecimal saleToCash = BigDecimal.ZERO;
            for (InvestmentChange change : changes) {
                if (change instanceof InvestmentChange.Sale sale && sale.date().equals(current)) {
                    BigDecimal before = pot;
                    BigDecimal wanted = sale.amount().orElseGet(
                            () -> before.multiply(sale.percent().orElseThrow()).movePointLeft(2));
                    BigDecimal sold = wanted.min(pot);
                    pot = pot.subtract(sold);
                    if (sale.target().isPresent()) {
                        transfers.computeIfAbsent(sale.target().get(), t -> new TreeMap<>())
                                .merge(sale.date(), sold, BigDecimal::add);
                    } else {
                        saleToCash = saleToCash.add(sold);
                    }
                }
            }

            // Drawdown always takes priority if contributionEnd and drawdownStart ever overlap.
            YearMonth month = current;
            if (drawdownStart.isPresent() && !month.isBefore(drawdownStart.get())) drawdownBegun = true;
            while (!pendingChanges.isEmpty() && !pendingChanges.getFirst().date().isAfter(month)) {
                var change = pendingChanges.removeFirst();
                drawdown = change.monthlyDrawdown();
                drawdownStopped = drawdown.signum() == 0;
                if (drawdownStart.isEmpty()) drawdownBegun = true;
            }
            boolean inDrawdown = drawdownBegun && !drawdownStopped;
            boolean inContribution = !inDrawdown && monthlyContribution.isPresent()
                    && !month.isBefore(effectiveContributionStart)
                    && contributionEnd.map(e -> !month.isAfter(e)).orElse(true);

            BigDecimal flow = saleToCash;
            if (inDrawdown) {
                BigDecimal draw = drawdown.min(pot);
                pot = pot.subtract(draw).max(BigDecimal.ZERO);
                flow = flow.add(draw);
            } else if (inContribution) {
                pot = pot.add(contribution);
                flow = flow.subtract(contribution);
            }

            if (!current.isBefore(from)) {
                consumer.accept(current, positionThisMonth, flow);
            }

            pot = pot.add(deposits.getOrDefault(current, BigDecimal.ZERO));

            current = current.plusMonths(1);
            if (inContribution) contribution = contribution.multiply(contributionFactor, MathContext.DECIMAL64);
            if (inDrawdown) drawdown = drawdown.multiply(drawdownFactor, MathContext.DECIMAL64);
        }
    }

    @FunctionalInterface
    private interface PotConsumer {
        void accept(YearMonth month, BigDecimal pot, BigDecimal flow);
    }
}
