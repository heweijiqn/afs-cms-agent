package com.afs.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The workspace fixture must look like a real book of business, not a uniform grid. */
class WorkspaceVariabilityTest {

    @Test
    void publisherPortfoliosAndDailyVolumesAreIrregular() {
        int campaigns = 0;
        int active = 0;
        int auditing = 0;
        int rejected = 0;
        Set<Integer> portfolioSizes = new HashSet<>();
        Set<Integer> activePerSite = new HashSet<>();
        Set<Integer> auditSlots = new HashSet<>();
        Set<Integer> rejectSlots = new HashSet<>();

        for (int site = 0; site < PlatformEconomics.SITE_COUNT; site++) {
            var slots = PlatformEconomics.slotsForSite(site);
            portfolioSizes.add(slots.size());
            campaigns += slots.size();
            int activeHere = 0;
            for (int slot : slots) {
                if (PlatformEconomics.isRunningActive(site, slot)) {
                    active++;
                    activeHere++;
                }
                String state = PlatformEconomics.campaignState(site, slot);
                if ("AUDITING".equals(state)) {
                    auditing++;
                    auditSlots.add(slot);
                }
                if ("REJECT".equals(state)) {
                    rejected++;
                    rejectSlots.add(slot);
                }
            }
            activePerSite.add(activeHere);
        }

        // 508 campaigns / 239 active across 32 publishers; neither is a multiple of 32.
        assertThat(campaigns).isBetween(480, 540);
        assertThat(campaigns % PlatformEconomics.SITE_COUNT).isNotZero();
        assertThat(active).isBetween(180, 280);
        assertThat(active % PlatformEconomics.SITE_COUNT).isNotZero();
        assertThat(portfolioSizes.size()).isGreaterThanOrEqualTo(6);
        assertThat(activePerSite.size()).isGreaterThanOrEqualTo(5);
        assertThat(auditing).isBetween(5, 40);
        assertThat(rejected).isBetween(3, 35);
        assertThat(auditSlots.size()).isGreaterThanOrEqualTo(3);
        assertThat(rejectSlots.size()).isGreaterThanOrEqualTo(3);
        assertThat(auditing + rejected).isLessThan(PlatformEconomics.SITE_COUNT * 2);

        // Campaign states are not tied to a fixed slot number across publishers.
        int site0Audit = PlatformEconomics.planFor(0).auditing().iterator().next();
        int site2Audit = PlatformEconomics.planFor(2).auditing().iterator().next();
        assertThat(site0Audit).isNotEqualTo(site2Audit);

        // Every publisher keeps at least one campaign per subtopic, so the content corpus does not
        // silently lose a topic when a publisher's portfolio is smaller than 20.
        for (int site = 0; site < PlatformEconomics.SITE_COUNT; site++) {
            Set<String> allTopics = new HashSet<>();
            for (var sub : PlatformEconomics.vertical(site).subtopics()) allTopics.add(sub.slug());
            Set<String> keptTopics = new HashSet<>();
            for (int slot : PlatformEconomics.slotsForSite(site)) {
                keptTopics.add(PlatformEconomics.subtopic(site, slot).slug());
            }
            assertThat(keptTopics).containsAll(allTopics);
        }

        // Delivery gaps: a 45-day active window must not produce one row for every calendar day.
        int activeSite = 0;
        int activeSlot = -1;
        for (int site = 0; site < PlatformEconomics.SITE_COUNT && activeSlot < 0; site++) {
            for (int slot : PlatformEconomics.slotsForSite(site)) {
                if (PlatformEconomics.isRunningActive(site, slot)) {
                    activeSite = site;
                    activeSlot = slot;
                    break;
                }
            }
        }
        var rows = PlatformEconomics.generateDailySeries(activeSite, activeSlot,
                LocalDate.of(2026, 10, 1), 45);
        assertThat(rows).isNotEmpty();
        assertThat(rows).hasSizeLessThan(45);
        assertThat(rows).hasSizeGreaterThan(25);
    }
}
