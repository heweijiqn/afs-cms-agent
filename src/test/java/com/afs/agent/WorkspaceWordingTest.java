package com.afs.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Wording normalisation, sequence mapping and per-day growth rules. */
class WorkspaceWordingTest {

    @Test
    void reviewAndQaLabelsAreRewrittenButDomainTermsStayNatural() {
        assertThat(WorkspaceWording.clean("TT_GB_ConsoleCoolingStand_creative-test_19"))
                .isEqualTo("TT_GB_ConsoleCoolingStand_creative_19");
        assertThat(WorkspaceWording.clean("TB_AU_LaundryRoutineOptimize_test_05"))
                .isEqualTo("TB_AU_LaundryRoutineOptimize_brand_05");
        assertThat(WorkspaceWording.clean("FB_AU_CgmAccuracyTest_prosp_01"))
                .isEqualTo("FB_AU_CgmAccuracy_prosp_01");
        assertThat(WorkspaceWording.clean("Best Foldable Treadmills for Small Apartments (2026 Tested)"))
                .isEqualTo("Best Foldable Treadmills for Small Apartments (2026 Review)");
        assertThat(WorkspaceWording.clean("Recovery Boots Put to the Test: 6 Picks Under $630 (2026)"))
                .contains("Long-Term Review").doesNotContain("Test");
        assertThat(WorkspaceWording.clean("Noise-Cancelling Headsets für klare Videocalls im Test im Direktvergleich: 10 Modelle"))
                .doesNotContain("Test");
        assertThat(WorkspaceWording.clean("Panneaux Solaires Pliables 200W : Test de Rendement 2026"))
                .isEqualTo("Panneaux Solaires Pliables 200W : Comparatif de Rendement 2026");
        assertThat(WorkspaceWording.clean("Good balance of test data and plain-language advice."))
                .isEqualTo("Good balance of hands-on data and plain-language advice.");
        assertThat(WorkspaceWording.clean("建议先小步测试，再逐步放量")).isEqualTo("建议先小步验证，再逐步放量");
        // Legitimate domain language is protected.
        assertThat(WorkspaceWording.clean("What should I know before taking a test drive at a dealership?"))
                .isEqualTo("What should I know before taking a test drive at a dealership?");
        assertThat(WorkspaceWording.clean("No Exam, No Blood Test: 5 Real Term Quotes Compared"))
                .isEqualTo("No Exam, No Blood Draw: 5 Real Term Quotes Compared");
        assertThat(WorkspaceWording.clean("Blood test results explained")).isEqualTo("Blood test results explained");
    }

    @Test
    void addedCampaignSequencesMapToPublishersAndPlatformIds() {
        assertThat(PlatformEconomics.siteIndexOfSequence(0)).isZero();
        assertThat(PlatformEconomics.slotOfSequence(0)).isZero();
        assertThat(PlatformEconomics.siteIndexOfSequence(524)).isEqualTo(26);
        assertThat(PlatformEconomics.slotOfSequence(524)).isEqualTo(4);
        // Daily additions start at sequence 640 and cycle publishers using slots 5..19.
        assertThat(PlatformEconomics.siteIndexOfSequence(640)).isZero();
        assertThat(PlatformEconomics.slotOfSequence(640)).isEqualTo(5);
        assertThat(PlatformEconomics.siteIndexOfSequence(641)).isEqualTo(1);
        assertThat(PlatformEconomics.slotOfSequence(641)).isEqualTo(5);
        Set<String> ids = new HashSet<>();
        for (int sequence = 640; sequence < 700; sequence++) {
            int site = PlatformEconomics.siteIndexOfSequence(sequence);
            int slot = PlatformEconomics.slotOfSequence(sequence);
            assertThat(site).isBetween(0, PlatformEconomics.SITE_COUNT - 1);
            assertThat(slot).isBetween(5, PlatformEconomics.SLOTS_PER_SITE - 1);
            String id = PlatformEconomics.platformResourceId(site, sequence);
            assertThat(id).matches("[0-9]+");
            assertThat(ids.add(id)).isTrue();
        }
    }

    @Test
    void dailyGrowthVolumesAreRandomLookingButDeterministic() {
        Set<Integer> campaignCounts = new HashSet<>();
        Set<Integer> articleCounts = new HashSet<>();
        Set<Integer> feedbackCounts = new HashSet<>();
        LocalDate start = LocalDate.of(2026, 12, 1);
        for (int i = 0; i < 90; i++) {
            LocalDate day = start.plusDays(i);
            int campaigns = WorkspaceDailyExpansion.dailyCampaignCount(day);
            int articles = WorkspaceDailyExpansion.dailyExtraArticleCount(day);
            int feedback = WorkspaceDailyExpansion.dailyFeedbackCount(day);
            assertThat(campaigns).isEqualTo(WorkspaceDailyExpansion.dailyCampaignCount(day));
            assertThat(campaigns).isBetween(10, 30);
            assertThat(articles).isBetween(10, 20);
            assertThat(feedback).isBetween(20, 50);
            campaignCounts.add(campaigns);
            articleCounts.add(articles);
            feedbackCounts.add(feedback);
        }
        assertThat(campaignCounts).hasSize(3);
        assertThat(articleCounts).hasSize(2);
        assertThat(feedbackCounts).hasSize(4);
    }
}
