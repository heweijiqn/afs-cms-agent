package com.afs.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Daily history growth must be random-looking per day but deterministic across both databases. */
class WorkspaceGrowthTest {

    @Test
    void dailyHistoricalGrowthIsBetweenThreeAndThirtyDaysAndDeterministic() {
        Set<Integer> values = new HashSet<>();
        LocalDate start = LocalDate.of(2026, 12, 1);
        for (int i = 0; i < 120; i++) {
            LocalDate date = start.plusDays(i);
            int first = WorkspaceDataTopUp.growthDays(date);
            int second = WorkspaceDataTopUp.growthDays(date);
            assertThat(first).isEqualTo(second);
            assertThat(first).isBetween(3, 30);
            values.add(first);
        }
        // Over four months we should see plenty of distinct values, not one fixed amount.
        assertThat(values.size()).isGreaterThanOrEqualTo(10);
        assertThat(WorkspaceDataTopUp.growthDays(LocalDate.of(2026, 12, 16)))
                .isBetween(3, 30);
    }
}
