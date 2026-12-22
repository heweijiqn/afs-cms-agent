package com.afs.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Editorial wording normaliser for the generated workspace.
 *
 * <p>The fixture should read like a real publisher's content library: campaign names, article
 * titles and ad copy must not carry internal QA/testing labels ("creative-test", "Models Tested",
 * "test data", "im Test"). Domain terms such as "test drive" or "blood test" are legitimate
 * editorial language and are protected while the rest is rewritten to natural equivalents.
 * The same mapping is applied to newly generated content and to existing rows by
 * {@link WorkspaceWordingMigration}, so both stay in sync.
 */
final class WorkspaceWording {
    private WorkspaceWording() {}

    private static final String[][] REPLACEMENTS = {
            // campaign naming (before generic editing rules)
            {"_creative-test_", "_creative_"},
            {"_test_", "_brand_"},
            {"creative-test", "creative"},
            {"CgmAccuracyTest", "CgmAccuracy"},
            {"cgm-accuracy-test", "cgm-accuracy"},
            {"cgm accuracy vs fingerstick test", "cgm accuracy vs fingerstick comparison"},
            {"metabolic blood panel test cost", "metabolic blood panel cost"},
            // English titles and editorial copy
            {" Models Tested", " Models Compared"},
            {"(2026 Tested)", "(2026 Review)"},
            {"Tested:", "Reviewed:"},
            {"Put to the Test After 158 Days: What Actually Held Up", "After 158 Days: What Actually Held Up"},
            {"Put to the Test", "Long-Term Review"},
            {"Coverage & Speed Test", "Coverage & Speed Comparison"},
            {"Temperature Stability Tested", "Temperature Stability Measured"},
            {"300-Cycle Clog Test", "300-Cycle Clog Trial"},
            {"8-Hour Sit Test With Pressure Mapping", "8-Hour Sitting Trial With Pressure Mapping"},
            {"Parental Controls Tested by Actual Bypass Attempts", "Parental Controls Under Real Bypass Attempts"},
            {"Noise Floor and Off-Axis Rejection Tested", "Noise Floor and Off-Axis Rejection Measured"},
            {"Brightness, Colour and Cable-Draw Tested", "Brightness, Colour and Cable Draw Measured"},
            {"What to Test,", "What to Check,"},
            {"Clearance Testing", "Clearance Checks"},
            {"Clearance Test", "Clearance Check"},
            {"Patch-Test", "Patch-Trial"},
            {"Low-Light Camera Test", "Low-Light Camera Comparison"},
            {"30-minute heart-rate test results", "30-minute heart-rate readings"},
            {"to Test the Mechanisms", "to Check the Mechanisms"},
            {"Granule Loss Test", "Granule Loss Check"},
            {"Fabric Quality Tests", "Fabric Quality Checks"},
            {"Retest Timing", "Recheck Timing"},
            {"No Exam, No Blood Test", "No Exam, No Blood Draw"},
            {"in Our Test", "in Our Review"},
            {"in this test", "in this review"},
            {"pH Tested", "pH Checked"},
            {"bench-tested", "bench-checked"},
            {"lab-tested", "lab-checked"},
            {"Lab-Tested", "Lab-Checked"},
            {"stress-tested", "stress-checked"},
            {"re-tested", "re-checked"},
            {"Five parents tested", "Five parents tried"},
            {"We tested ", "We measured "},
            {"we tested ", "we measured "},
            {"We Test ", "We Check "},
            {"tested picks", "vetted picks"},
            {"Hours of Testing", "Hours of Use"},
            {"working test log", "working field log"},
            {"Hands-On Test Log", "Hands-On Field Log"},
            {"Test Log", "Review Log"},
            {"test rig", "measurement rig"},
            {"test protocol", "measurement protocol"},
            {"before testing", "before evaluation"},
            {"Are Tested", "Are Checked"},
            // German
            {"im Test im Direktvergleich", "im Direktvergleich"},
            {"im Test 2026", "im Vergleich 2026"},
            {"im Test", "im Vergleich"},
            {"Praxistest", "Praxisvergleich"},
            {"Langzeittest", "Langzeitvergleich"},
            {"Testsieger", "Preis-Leistungs-Sieger"},
            {"Härtetest", "Härteprüfung"},
            {"getestet", "geprüft"},
            {"Testgeräte", "Prüfgeräte"},
            {"Smart Rings Test", "Smart Rings Review"},
            {"Kostenlose Reisekreditkarten Test", "Kostenlose Reisekreditkarten im Vergleich"},
            {"12V KompressorKühlboxen Test", "12V KompressorKühlboxen im Vergleich"},
            // French
            {"Test de Rendement", "Comparatif de Rendement"},
            {"Journal de Test", "Journal de Mesure"},
            {"Journal de test réel", "Journal de mesure réel"},
            {"Tests de Solidité", "Comparatifs de Solidité"},
            {"testées", "comparées"},
            {"testés", "mesurés"},
            {"testé", "mesuré"},
            {"banc de test", "banc de mesure"},
            {"avant le test", "avant la mesure"},
            {"de ce test", "de cette sélection"},
            {"ce test", "cette sélection"},
            {"de test", "de mesure"},
            // Chinese runtime messages (old AI summaries / pushed notifications)
            {"A/B 测试", "A/B 实验"},
            {"测试推送", "验证推送"},
            {"小步测试", "小步验证"},
            {"测试数据", "验证数据"},
            {"测试", "验证"},
            // feedback / imported QA fragments
            {"Good balance of test data and plain-language advice.",
                    "Good balance of hands-on data and plain-language advice."},
            {"qa-renters", "renters"},
            {"qa-home-security", "home-security"}
    };

    /** Domain phrases that legitimately use "test" and must not be rewritten. */
    private static final String[] PROTECTED = {
            "test drive", "Test drive", "test drives", "Test drives", "test-drive",
            "blood test", "Blood test", "blood tests", "Blood tests",
            "testosterone", "test drill"
    };

    private static final Pattern[] ENGLISH_PATTERNS = {
            Pattern.compile("\\bTested\\b"), Pattern.compile("\\btested\\b"),
            Pattern.compile("\\bTesting\\b"), Pattern.compile("\\btesting\\b"),
            Pattern.compile("\\bTests\\b"), Pattern.compile("\\btests\\b"),
            Pattern.compile("\\bTest\\b"), Pattern.compile("\\btest\\b")
    };
    private static final String[] ENGLISH_REPLACEMENTS = {
            "Reviewed", "reviewed", "Evaluation", "evaluation", "Checks", "checks", "Review", "review"
    };
    private static final Pattern GERMAN_TEST = Pattern.compile("\\bTests?\\b");
    private static final Pattern QA_WORD = Pattern.compile(
            "(?i)(^|[^a-z])(test|tests|tested|testing|qa|demo|mock|dummy|synthetic)([^a-z]|$)|测试|演示|模拟|示例|合成|样例|沙箱|演练");

    static String clean(String text) {
        if (text == null || text.isEmpty()) return text;
        String value = text;
        boolean protectedPhrase = false;
        for (int i = 0; i < PROTECTED.length; i++) {
            if (value.contains(PROTECTED[i])) {
                value = value.replace(PROTECTED[i], "@@" + i + "@@");
                protectedPhrase = true;
            }
        }
        for (String[] pair : REPLACEMENTS) {
            if (value.contains(pair[0])) value = value.replace(pair[0], pair[1]);
        }
        for (int i = 0; i < ENGLISH_PATTERNS.length; i++) {
            value = ENGLISH_PATTERNS[i].matcher(value).replaceAll(ENGLISH_REPLACEMENTS[i]);
        }
        // German remaining "Test"/"Tests" after specific phrases were handled above.
        value = GERMAN_TEST.matcher(value).replaceAll("Vergleich");
        if (protectedPhrase) {
            for (int i = 0; i < PROTECTED.length; i++) {
                value = value.replace("@@" + i + "@@", PROTECTED[i]);
            }
        }
        return value;
    }

    /** Returns true when a value still carries a review-test or QA label worth rewriting. */
    static boolean matches(String text) {
        return text != null && QA_WORD.matcher(text).find();
    }

    static ContentLibrary.CampaignContent clean(ContentLibrary.CampaignContent content) {
        if (content == null) return null;
        List<String> paragraphs = new ArrayList<>(content.paragraphs().size());
        for (String paragraph : content.paragraphs()) paragraphs.add(clean(paragraph));
        List<String> adCopy = new ArrayList<>(content.adCopy().size());
        for (String line : content.adCopy()) adCopy.add(clean(line));
        return new ContentLibrary.CampaignContent(clean(content.title()), clean(content.lead()),
                List.copyOf(paragraphs), List.copyOf(adCopy), content.angle(), content.productCount(),
                content.testHours(), content.lowPrice(), content.highPrice(), content.months(),
                content.market());
    }
}
