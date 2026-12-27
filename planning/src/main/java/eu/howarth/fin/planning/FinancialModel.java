package eu.howarth.fin.planning;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.*;

public class FinancialModel {

    private final List<FinancialItem> items;

    public FinancialModel(List<FinancialItem> items) {
        this.items = List.copyOf(items);
    }

    public ModelProjection project(YearMonth from, YearMonth to) {
        BigDecimal liquidity = items.stream()
                .map(FinancialItem::startingLiquidity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        List<Computed> computed = compute(from, to);

        // Aggregate flows per month across all items, and track per-item
        NavigableMap<YearMonth, BigDecimal> flowsByMonth = new TreeMap<>();
        Map<String, NavigableMap<YearMonth, BigDecimal>> itemFlows = new LinkedHashMap<>();
        for (int i = 0; i < items.size(); i++) {
            var flows = computed.get(i).flows();
            flows.forEach((month, flow) -> flowsByMonth.merge(month, flow, BigDecimal::add));
            if (!flows.isEmpty()) {
                itemFlows.merge(items.get(i).name(), new TreeMap<>(flows), (a, b) -> {
                    b.forEach((m, v) -> a.merge(m, v, BigDecimal::add));
                    return a;
                });
            }
        }

        // Aggregate positions per month and track per-item
        NavigableMap<YearMonth, BigDecimal> totalPositions = new TreeMap<>();
        Map<String, NavigableMap<YearMonth, BigDecimal>> itemPositions = new LinkedHashMap<>();
        for (int i = 0; i < items.size(); i++) {
            var pos = computed.get(i).positions();
            pos.forEach((month, value) -> totalPositions.merge(month, value, BigDecimal::add));
            if (!pos.isEmpty()) {
                itemPositions.merge(items.get(i).name(), new TreeMap<>(pos), (a, b) -> {
                    b.forEach((m, v) -> a.merge(m, v, BigDecimal::add));
                    return a;
                });
            }
        }

        NavigableMap<YearMonth, BigDecimal> netWorth     = new TreeMap<>();
        NavigableMap<YearMonth, BigDecimal> cashPosition = new TreeMap<>();
        List<SolvencyWarning> warnings = new ArrayList<>();

        BigDecimal cash = liquidity;
        YearMonth current = from;
        while (!current.isAfter(to)) {
            cash = cash.add(flowsByMonth.getOrDefault(current, BigDecimal.ZERO));
            cashPosition.put(current, cash);

            BigDecimal positions = totalPositions.getOrDefault(current, BigDecimal.ZERO);
            netWorth.put(current, positions.add(cash));

            if (cash.compareTo(BigDecimal.ZERO) < 0) {
                warnings.add(new SolvencyWarning(current, cash));
            }

            current = current.plusMonths(1);
        }

        return new ModelProjection(netWorth, cashPosition, Map.copyOf(itemPositions), Map.copyOf(itemFlows), List.copyOf(warnings));
    }

    private record Computed(NavigableMap<YearMonth, BigDecimal> positions, NavigableMap<YearMonth, BigDecimal> flows) {}

    /**
     * Projects every item. An investment that sells into another one is run first, so the
     * target can be given the money; the order is worked out here and loops are rejected.
     */
    private List<Computed> compute(YearMonth from, YearMonth to) {
        Map<String, Integer> investmentByName = new HashMap<>();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i) instanceof Investment) investmentByName.putIfAbsent(items.get(i).name(), i);
        }

        Map<Integer, List<Integer>> targetsOf = new HashMap<>();
        for (int i = 0; i < items.size(); i++) {
            if (!(items.get(i) instanceof Investment source)) continue;
            for (String target : source.transferTargets()) {
                Integer t = investmentByName.get(target);
                if (t == null) {
                    throw new IllegalArgumentException("'" + source.name() + "' sells into '" + target
                            + "', which is not an investment in the plan");
                }
                targetsOf.computeIfAbsent(i, k -> new ArrayList<>()).add(t);
            }
        }

        List<Integer> order = new ArrayList<>();
        Map<Integer, Integer> state = new HashMap<>(); // 1 visiting, 2 done
        Deque<Integer> path = new ArrayDeque<>();
        for (int i = 0; i < items.size(); i++) visit(i, targetsOf, state, path, order);
        Collections.reverse(order); // sources before their targets

        Map<Integer, Map<YearMonth, BigDecimal>> deposits = new HashMap<>();
        Computed[] result = new Computed[items.size()];
        for (int i : order) {
            FinancialItem item = items.get(i);
            if (item instanceof Investment inv) {
                var run = inv.simulate(from, to, deposits.getOrDefault(i, Map.of()));
                result[i] = new Computed(run.positions(), run.flows());
                run.transfers().forEach((target, byMonth) -> byMonth.forEach((month, amount) ->
                        deposits.computeIfAbsent(investmentByName.get(target), k -> new HashMap<>())
                                .merge(month, amount, BigDecimal::add)));
            } else {
                result[i] = new Computed(item.positions(from, to), item.flows(from, to));
            }
        }
        return Arrays.asList(result);
    }

    private void visit(int i, Map<Integer, List<Integer>> targetsOf, Map<Integer, Integer> state,
                       Deque<Integer> path, List<Integer> order) {
        Integer seen = state.get(i);
        if (seen != null && seen == 2) return;
        if (seen != null && seen == 1) {
            List<String> names = new ArrayList<>();
            boolean inLoop = false;
            for (var it = path.descendingIterator(); it.hasNext(); ) {
                int p = it.next();
                if (p == i) inLoop = true;
                if (inLoop) names.add(items.get(p).name());
            }
            names.add(items.get(i).name());
            throw new IllegalArgumentException("Sales form a loop: " + String.join(" -> ", names));
        }
        state.put(i, 1);
        path.push(i);
        for (int t : targetsOf.getOrDefault(i, List.of())) visit(t, targetsOf, state, path, order);
        path.pop();
        state.put(i, 2);
        order.add(i);
    }
}
