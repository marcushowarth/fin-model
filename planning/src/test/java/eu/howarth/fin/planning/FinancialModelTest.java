package eu.howarth.fin.planning;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class FinancialModelTest {

    private static final YearMonth JAN = YearMonth.of(2024, 1);
    private static final YearMonth FEB = YearMonth.of(2024, 2);
    private static final YearMonth MAR = YearMonth.of(2024, 3);

    // --- Coverage of every month in range ---

    @Test
    void project_allMonthsPresentInResults() {
        var proj = new FinancialModel(List.of()).project(JAN, MAR);
        assertEquals(3, proj.netWorth().size());
        assertTrue(proj.netWorth().containsKey(JAN));
        assertTrue(proj.netWorth().containsKey(FEB));
        assertTrue(proj.netWorth().containsKey(MAR));
    }

    // --- Empty model ---

    @Test
    void project_emptyModel_zeroNetWorthAndCash() {
        var proj = new FinancialModel(List.of()).project(JAN, JAN);
        assertAmount("0", proj.netWorth().get(JAN));
        assertAmount("0", proj.cashPosition().get(JAN));
    }

    @Test
    void project_emptyModel_noWarnings() {
        assertTrue(new FinancialModel(List.of()).project(JAN, MAR).warnings().isEmpty());
    }

    // --- Cash position ---

    @Test
    void project_bankAccountOnly_cashEqualsStartBalance() {
        var proj = new FinancialModel(List.of(
                new BankAccount("savings", "", bd("10000"))
        )).project(JAN, JAN);
        assertAmount("10000", proj.cashPosition().get(JAN));
    }

    @Test
    void project_multipleBankAccounts_liquiditiesSummed() {
        var proj = new FinancialModel(List.of(
                new BankAccount("current", "", bd("1000")),
                new BankAccount("savings", "", bd("9000"))
        )).project(JAN, JAN);
        assertAmount("10000", proj.cashPosition().get(JAN));
    }

    @Test
    void project_income_accumulatesCashEachMonth() {
        var proj = new FinancialModel(List.of(
                new Income("salary", "", JAN, Optional.empty(), bd("1000"), BigDecimal.ZERO)
        )).project(JAN, MAR);
        assertAmount("1000", proj.cashPosition().get(JAN));
        assertAmount("2000", proj.cashPosition().get(FEB));
        assertAmount("3000", proj.cashPosition().get(MAR));
    }

    @Test
    void project_expenditure_reducesCashEachMonth() {
        var proj = new FinancialModel(List.of(
                new BankAccount("bank", "", bd("5000")),
                new Expenditure("bills", "", JAN, Optional.of(MAR), bd("1000"), BigDecimal.ZERO)
        )).project(JAN, MAR);
        assertAmount("4000", proj.cashPosition().get(JAN));
        assertAmount("3000", proj.cashPosition().get(FEB));
        assertAmount("2000", proj.cashPosition().get(MAR));
    }

    @Test
    void project_bankAccountAndIncome_startBalancePlusCumulativeFlows() {
        var proj = new FinancialModel(List.of(
                new BankAccount("bank", "", bd("5000")),
                new Income("salary", "", JAN, Optional.empty(), bd("1000"), BigDecimal.ZERO)
        )).project(JAN, FEB);
        assertAmount("6000", proj.cashPosition().get(JAN));
        assertAmount("7000", proj.cashPosition().get(FEB));
    }

    // --- Net worth ---

    @Test
    void project_assetAddsToNetWorthNotCash() {
        var proj = new FinancialModel(List.of(
                new Asset("flat", "", JAN, bd("200000"), BigDecimal.ZERO, Optional.empty()),
                new BankAccount("savings", "", bd("10000"))
        )).project(JAN, JAN);
        assertAmount("10000",  proj.cashPosition().get(JAN));
        assertAmount("210000", proj.netWorth().get(JAN));
    }

    @Test
    void project_liabilityReducesNetWorth() {
        var proj = new FinancialModel(List.of(
                new Asset("house", "", JAN, bd("200000"), BigDecimal.ZERO, Optional.empty()),
                new Liability("mortgage", "", JAN, bd("150000"), BigDecimal.ZERO, bd("1000")),
                new BankAccount("bank", "", bd("5000"))
        )).project(JAN, JAN);
        // cashPosition = 5000 - 1000 (repayment) = 4000
        // item positions: house=200000, mortgage=-150000 → 50000
        // netWorth = 50000 + 4000 = 54000
        assertAmount("4000",  proj.cashPosition().get(JAN));
        assertAmount("54000", proj.netWorth().get(JAN));
    }

    @Test
    void project_assetSale_proceedsFlowToCash_netWorthUnchanged() {
        // Asset sold in Feb — net worth should be the same before and after (converted, not created)
        var flat = new Asset("flat", "", JAN, bd("100000"), BigDecimal.ZERO, Optional.of(FEB));
        var proj = new FinancialModel(List.of(flat)).project(JAN, FEB);
        // Jan: position=100000, cash=0, netWorth=100000
        // Feb: position=0 (sold), cash=100000 (proceeds), netWorth=100000
        assertAmount("0",      proj.cashPosition().get(JAN));
        assertAmount("100000", proj.cashPosition().get(FEB));
        assertAmount("100000", proj.netWorth().get(JAN));
        assertAmount("100000", proj.netWorth().get(FEB));
    }

    // --- Solvency warnings ---

    @Test
    void project_solvencyWarning_whenCashGoesNegative() {
        var proj = new FinancialModel(List.of(
                new BankAccount("bank", "", bd("500")),
                new Expenditure("car", "", JAN, Optional.empty(), bd("1000"), BigDecimal.ZERO)
        )).project(JAN, JAN);
        assertEquals(1, proj.warnings().size());
        assertEquals(JAN, proj.warnings().get(0).month());
        assertAmount("-500", proj.warnings().get(0).cashPosition());
    }

    @Test
    void project_noWarning_whenCashPositiveThroughout() {
        var proj = new FinancialModel(List.of(
                new BankAccount("bank", "", bd("5000")),
                new Expenditure("bills", "", JAN, Optional.of(MAR), bd("1000"), BigDecimal.ZERO)
        )).project(JAN, MAR);
        assertTrue(proj.warnings().isEmpty());
    }

    @Test
    void project_warningGeneratedForEveryNegativeMonth() {
        var proj = new FinancialModel(List.of(
                new Expenditure("bills", "", JAN, Optional.of(MAR), bd("1000"), BigDecimal.ZERO)
        )).project(JAN, MAR);
        assertEquals(3, proj.warnings().size());
    }

    // --- Item positions ---

    @Test
    void project_itemPositions_trackedByName() {
        var flat = new Asset("flat", "family home", JAN, bd("200000"), BigDecimal.ZERO, Optional.empty());
        var proj = new FinancialModel(List.of(flat)).project(JAN, JAN);
        assertTrue(proj.itemPositions().containsKey("flat"));
        assertAmount("200000", proj.itemPositions().get("flat").get(JAN));
    }

    // --- Item flows ---

    @Test
    void project_itemFlows_trackedByName() {
        var salary = new Income("salary", "job", JAN, Optional.empty(), bd("1000"), BigDecimal.ZERO);
        var proj = new FinancialModel(List.of(salary)).project(JAN, MAR);
        assertTrue(proj.itemFlows().containsKey("salary"));
        assertAmount("1000", proj.itemFlows().get("salary").get(JAN));
        assertAmount("1000", proj.itemFlows().get("salary").get(FEB));
        assertAmount("1000", proj.itemFlows().get("salary").get(MAR));
    }

    @Test
    void project_itemFlows_expenditureIsNegative() {
        var bills = new Expenditure("bills", "", JAN, Optional.of(MAR), bd("200"), BigDecimal.ZERO);
        var proj = new FinancialModel(List.of(bills)).project(JAN, MAR);
        assertAmount("-200", proj.itemFlows().get("bills").get(JAN));
    }

    @Test
    void project_itemFlows_appliesGrowthRateCompounding() {
        // 12% annual growth compounded monthly — month 2 should be higher than month 1
        var salary = new Income("salary", "", JAN, Optional.empty(), bd("1000"), bd("0.12"));
        var proj = new FinancialModel(List.of(salary)).project(JAN, FEB);
        var jan = proj.itemFlows().get("salary").get(JAN);
        var feb = proj.itemFlows().get("salary").get(FEB);
        assertTrue(feb.compareTo(jan) > 0, () -> "Expected " + feb + " > " + jan);
    }

    @Test
    void project_itemFlows_itemsWithNoFlows_absentFromMap() {
        var flat = new Asset("flat", "", JAN, bd("200000"), BigDecimal.ZERO, Optional.empty());
        var proj = new FinancialModel(List.of(flat)).project(JAN, JAN);
        assertFalse(proj.itemFlows().containsKey("flat"));
    }

    // --- Sales into another investment ---

    private static final YearMonth APR = YearMonth.of(2024, 4);
    private static final YearMonth JUN = YearMonth.of(2024, 6);

    private static Investment pot(String name, YearMonth start, String value) {
        return new Investment(name, "", start, bd(value), BigDecimal.ZERO, Optional.empty(), Optional.empty(),
                BigDecimal.ZERO, Optional.empty(), Optional.empty(), Optional.empty(), BigDecimal.ZERO);
    }

    private static InvestmentChange.Sale saleInto(String target, YearMonth date, String amount) {
        return new InvestmentChange.Sale(date, Optional.of(bd(amount)), Optional.empty(), Optional.of(target));
    }

    private static InvestmentChange.Sale percentInto(String target, YearMonth date, String percent) {
        return new InvestmentChange.Sale(date, Optional.empty(), Optional.of(bd(percent)), Optional.of(target));
    }

    @Test
    void transfer_targetPotRisesFromTheMonthAfterTheSale_sourceShowsNoCashFlow() {
        var proj = new FinancialModel(List.of(
                pot("SIPP", JAN, "100000").withChanges(saleInto("SIPP cash", MAR, "30000")),
                pot("SIPP cash", JAN, "0")
        )).project(JAN, JUN);

        assertAmount("100000", proj.itemPositions().get("SIPP").get(MAR));
        assertAmount("70000", proj.itemPositions().get("SIPP").get(APR));
        assertAmount("0", proj.itemPositions().get("SIPP cash").get(MAR));
        assertAmount("30000", proj.itemPositions().get("SIPP cash").get(APR));
        assertFalse(proj.itemFlows().containsKey("SIPP"));
    }

    @Test
    void transfer_cashPositionAndNetWorthAreUnchanged() {
        var proj = new FinancialModel(List.of(
                pot("SIPP", JAN, "100000").withChanges(saleInto("SIPP cash", MAR, "30000")),
                pot("SIPP cash", JAN, "0")
        )).project(JAN, JUN);

        proj.cashPosition().values().forEach(v -> assertAmount("0", v));
        proj.netWorth().values().forEach(v -> assertAmount("100000", v));
    }

    @Test
    void transfer_percentageUsesTheSourcePotAfterItsEarlierSales() {
        var proj = new FinancialModel(List.of(
                pot("A", JAN, "100000").withChanges(percentInto("B", FEB, "50"), percentInto("B", MAR, "50")),
                pot("B", JAN, "0")
        )).project(JAN, JUN);

        assertAmount("50000", proj.itemPositions().get("B").get(MAR));
        assertAmount("75000", proj.itemPositions().get("B").get(APR));
    }

    @Test
    void transfer_aChain_isResolvedInOrderWhateverTheListOrder() {
        var proj = new FinancialModel(List.of(
                pot("C", JAN, "0"),
                pot("B", JAN, "0").withChanges(percentInto("C", MAR, "100")),
                pot("A", JAN, "1000").withChanges(saleInto("B", FEB, "1000"))
        )).project(JAN, JUN);

        assertAmount("1000", proj.itemPositions().get("B").get(MAR));
        assertFalse(proj.itemPositions().get("B").containsKey(APR), "B sold out, so it ends");
        assertAmount("1000", proj.itemPositions().get("C").get(APR));
    }

    @Test
    void transfer_aLoopIsRejected() {
        var ex = assertThrows(IllegalArgumentException.class, () -> new FinancialModel(List.of(
                pot("A", JAN, "100").withChanges(saleInto("B", FEB, "10")),
                pot("B", JAN, "100").withChanges(saleInto("A", FEB, "10"))
        )).project(JAN, JUN));
        assertTrue(ex.getMessage().contains("loop"), ex.getMessage());

        assertThrows(IllegalArgumentException.class, () -> new FinancialModel(List.of(
                pot("A", JAN, "100").withChanges(saleInto("A", FEB, "10"))
        )).project(JAN, JUN));
    }

    @Test
    void transfer_aMissingOrNonInvestmentTargetIsRejected() {
        var missing = assertThrows(IllegalArgumentException.class, () -> new FinancialModel(List.of(
                pot("A", JAN, "100").withChanges(saleInto("nowhere", FEB, "10"))
        )).project(JAN, JUN));
        assertTrue(missing.getMessage().contains("nowhere"), missing.getMessage());

        assertThrows(IllegalArgumentException.class, () -> new FinancialModel(List.of(
                pot("A", JAN, "100").withChanges(saleInto("bank", FEB, "10")),
                new BankAccount("bank", "", bd("5"))
        )).project(JAN, JUN));
    }

    @Test
    void transfer_intoAnInvestmentThatStartsLater_isAddedToItsStartingValue() {
        var proj = new FinancialModel(List.of(
                pot("A", JAN, "100").withChanges(saleInto("B", FEB, "40")),
                pot("B", MAR, "10")
        )).project(JAN, JUN);

        assertAmount("50", proj.itemPositions().get("B").get(MAR));
    }

    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                () -> "Expected " + expected + " but was " + actual);
    }

    private static BigDecimal bd(String val) {
        return new BigDecimal(val);
    }
}
