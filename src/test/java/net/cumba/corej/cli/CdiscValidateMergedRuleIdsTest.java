package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import net.cumba.corej.core.run.StudyValidationService;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * The CLI over a corpus that merged per-domain copies
 * ({@code PLAN-bugfix-corej-rule-per-domain-copies} MD-6, MD-7, MD-8, MD-19, phase B4): no CLI code
 * - the engine maps - so these pin what a user of {@code -r} / {@code -er} sees.
 * {@code -er <removed id>} excludes the survivor in EVERY dataset it covers (the owner's contract:
 * <i>"disabled (by id) for all domains"</i>), {@code -r <removed
 * id>} runs it, each with the engine's INFO line and the survivor's widened-reach line, and the ids
 * in none of the selected packages get ONE WARNING naming them all (MD-8, owner 2026-11-24). The
 * corpus is synthetic: one package carrying the survivor and its {@code ruleIdMap} row, and the
 * manifest carrying the same row.
 */
@ExtendWith(WorkingDirectoryStaysCleanExtension.class)
@ExtendWith(HomeStaysCleanExtension.class)
class CdiscValidateMergedRuleIdsTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String SURVIVOR = "CORE-TEST-MRG-SURV";

    /** A rule nothing was merged into: an exclusion of the survivor leaves it to run. */
    private static final String KEPT = "CORE-TEST-MRG-KEEP";

    /** The removed per-domain copy: it covered VS only. */
    private static final String REMOVED = "CORE-TEST-MRG-VS";

    private static final String ROW = """
            "%s": {"survivor": "%s", "class": "UNION",
              "scope": {"Domains": {"Include": ["VS"]}}}""".formatted(REMOVED, SURVIVOR);

    @TempDir
    Path tempDir;

    private Path source() throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("study"));
        Files.writeString(dir.resolve("lb.csv"), "STUDYID,DOMAIN,USUBJID\nS1,LB,S1-01\n",
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("vs.csv"), "STUDYID,DOMAIN,USUBJID\nS1,VS,S1-01\n",
                StandardCharsets.UTF_8);
        return dir;
    }


    private Path corpus() throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules"));
        Files.writeString(dir.resolve("rules-sdtmig-3-4.json"), """
                {"rules": {
                  "s1": {"Core": {"Id": "%s"},
                         "Scope": {"Domains": {"Include": ["LB", "VS"]}},
                         "Check": {"expression": "STUDYID == \\"S1\\""}},
                  "k1": {"Core": {"Id": "%s"},
                         "Scope": {"Domains": {"Include": ["LB"]}},
                         "Check": {"expression": "STUDYID == \\"S1\\""}}
                 },
                 "ruleIdMap": {%s}}
                """.formatted(SURVIVOR, KEPT, ROW), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("packages.json"), """
                {"generatedFrom": "test", "packages": [
                  {"file": "rules-sdtmig-3-4.json", "family": "CDISC", "standard": "sdtmig",
                   "version": "3-4", "ruleCount": 2}],
                 "ruleIdMap": {%s}}
                """.formatted(ROW), StandardCharsets.UTF_8);
        return dir;
    }

    /** One offline run; its report and the engine's INFO-and-above lines. */
    private record Run(JsonNode report, List<String> lines, String err)
    {

        long issues(String aRule, String aDataset)
        {
            long n = 0;
            for (JsonNode row : report.path("Issue_Details"))
            {
                if (aRule.equals(row.path("core_id").asText())
                        && aDataset.equalsIgnoreCase(row.path("dataset").asText()))
                {
                    n++;
                }
            }
            return n;
        }


        boolean says(String aText)
        {
            return lines.stream().anyMatch(l -> l.contains(aText));
        }


        /** Whether a line at WARNING (RV-P51T2b N1: not only that it exists) holds the text. */
        boolean warns(String aText)
        {
            return lines.stream().anyMatch(
                    l -> l.startsWith(Level.WARNING.getName() + ": ") && l.contains(aText));
        }
    }

    private Run run(String aName, String... aSelection) throws Exception
    {
        Path report = tempDir.resolve(aName + ".json");
        List<String> argv = new ArrayList<>(
                List.of("-d", source().toString(), "-o", report.toString(), "-rp", "sdtmig-3-4",
                        "-mp", "sdtmig/3-4", "--rules-dir", corpus().toString()));
        argv.addAll(List.of(aSelection));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        List<String> lines;
        int rc;
        try (LoggerCapture log = LoggerCapture.attach(StudyValidationService.class.getName()))
        {
            rc = OfflineCli.run(argv.toArray(new String[0]),
                    new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));
            lines = log.records().stream().filter(
                    r -> r.getLevel().intValue() >= Level.INFO.intValue() && r.getMessage() != null)
                    .map(r -> r.getLevel().getName() + ": "
                            + java.text.MessageFormat.format(r.getMessage(), r.getParameters()))
                    .toList();
        }
        String errText = err.toString(StandardCharsets.UTF_8);
        assertEquals(0, rc, errText);
        return new Run(MAPPER.readTree(report.toFile()), lines, errText);
    }


    @Test
    void controlTheSurvivorFlagsBothDatasets() throws Exception
    {
        Run r = run("control");
        assertEquals(1, r.issues(SURVIVOR, "lb.csv"));
        assertEquals(1, r.issues(SURVIVOR, "vs.csv"));
        assertTrue(!r.says("was merged into"), "nothing named, nothing announced: " + r.lines());
    }


    @Test
    void excludingTheRemovedIdExcludesTheSurvivorInEveryDataset_andSaysSo() throws Exception
    {
        Run r = run("excluded", "-er", REMOVED);
        assertEquals(0, r.issues(SURVIVOR, "vs.csv"), "the removed id's own domain");
        assertEquals(0, r.issues(SURVIVOR, "lb.csv"),
                "and LB, which the removed id never covered (MD-7)");
        assertEquals(1, r.issues(KEPT, "lb.csv"), "control: the run ran, the other rule fired");
        assertTrue(r.says("Rule " + REMOVED + " was merged into " + SURVIVOR + "; excluding "
                + SURVIVOR + ", in every dataset it covers"), r.lines().toString());
        assertTrue(r.says("Rule " + SURVIVOR + " also covers what the rule(s) merged into it"
                + " covered: " + REMOVED + " (Domains VS)"), r.lines().toString());
    }


    @Test
    void selectingTheRemovedIdRunsTheSurvivorInEveryDataset_andSaysSo() throws Exception
    {
        Run r = run("selected", "-r", REMOVED);
        assertEquals(1, r.issues(SURVIVOR, "vs.csv"));
        assertEquals(1, r.issues(SURVIVOR, "lb.csv"));
        assertTrue(r.says("Rule " + REMOVED + " was merged into " + SURVIVOR + "; selecting "
                + SURVIVOR + ", in every dataset it covers"), r.lines().toString());
    }


    @Test
    void theIdsNotInTheSelectedPackagesAreOneWarning_aNamedSurvivorAnnouncesItsReach()
        throws Exception
    {
        Run r = run("unknown", "-r", "CORE-TEST-MRG-NONE-B", "-r", SURVIVOR, "-r",
                "CORE-TEST-MRG-NONE-A");
        assertEquals(1, r.issues(SURVIVOR, "lb.csv"));
        assertTrue(r.warns("2 rule ids in the run's rule include list are not in the selected"
                + " packages and select nothing: CORE-TEST-MRG-NONE-A, CORE-TEST-MRG-NONE-B"),
                r.lines().toString());
        assertEquals(1, r.lines().stream().filter(l -> l.contains("CORE-TEST-MRG-NONE")).count(),
                "one WARNING for the list (MD-8, owner 2026-11-24), not one per id");
        assertTrue(r.says("Rule " + SURVIVOR + " also covers what the rule(s) merged into it"
                + " covered: " + REMOVED + " (Domains VS)"), r.lines().toString());
        assertTrue(!r.says("was merged into"), "the survivor itself is no removed id");
    }
}
