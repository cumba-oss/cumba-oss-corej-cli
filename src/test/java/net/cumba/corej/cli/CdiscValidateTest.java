package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Tests {@link CdiscValidate#run(String[], PrintStream, PrintStream)}. Coverage focuses on the
 * argument parser, the help / usage branches, and the early validation-stage exit codes (missing
 * inputs, bad paths, threads ≤ 0). The full validator engine invocation requires a CDISC Library
 * API key + heavy library loads and is intentionally not exercised here.
 */
// Reflective bridge in test infrastructure; RuntimeException is the correct wrapping.
@SuppressWarnings("RethrowReflectiveOperationExceptionAsLinkageError")
@org.junit.jupiter.api.extension.ExtendWith(WorkingDirectoryStaysCleanExtension.class)
@org.junit.jupiter.api.extension.ExtendWith(HomeStaysCleanExtension.class)
class CdiscValidateTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void run_help_short_printsUsageToStdout() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-h"
        }, cap.out, cap.err);

        assertEquals(0, rc);
        assertTrue(cap.outAsString().contains("Usage: CdiscValidate"));
    }


    @Test
    void run_help_long_printsUsageToStdout() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "--help"
        }, cap.out, cap.err);

        assertEquals(0, rc);
        assertTrue(cap.outAsString().contains("Usage: CdiscValidate"));
    }


    @Test
    void run_unknownOption_returns2_writesError() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "--totally-bogus"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("Unknown option"));
    }


    @Test
    void run_missingValueForFlag_returns2() throws Exception
    {
        Captured cap = capture();
        // ⚑ --standard used to be the sample flag here; it is removed, so the subject (a live
        // flag given no value) needs a live flag. --data still takes one.
        int rc = OfflineCli.run(new String[]
        {
                "--data"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("Missing value"));
    }


    @Test
    void run_threadsNotNumeric_returns2() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-t", "abc", "-d", "/tmp"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("--threads expects a positive integer"));
    }


    @Test
    void run_threadsZero_returns2() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-t", "0", "-d", "/tmp"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("--threads must be"));
    }


    /** PLAN-use-case-scope-filter T1-3: a use-case LIST is a usage error, exit 2, value named. */
    @Test
    void run_useCaseList_returns2() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-uc", "INDH, PROD", "-d", "/tmp"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("the use case must be a single code"),
                cap.errAsString());
        assertTrue(cap.errAsString().contains("'INDH, PROD'"), cap.errAsString());
    }


    /**
     * ⛔ Plan 2 (R5): {@code -s} / {@code --standard} was removed. The old subject here was
     * "--standard and --version are required"; the successor is that the flag is refused by name
     * through {@code run}'s exit-code-2 path, like {@code -ss} and {@code -sdtmv} below.
     */
    @Test
    void run_removedStandardFlag_returns2() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-s", "sdtmig", "-d", "/tmp"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("-s / --standard was removed"), cap.errAsString());
    }


    @Test
    void run_missingDataAndDefineXml_returns2() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[] {}, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("--data") || cap.errAsString().contains("required"));
    }


    @Test
    void run_unsupportedOutputFormat_returns2() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", "/tmp", "-of", "xml"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("Only --output-format json"));
    }


    @Test
    void run_removedSubstandardOption_returns2NamingTheReplacement() throws Exception
    {
        // F5: end-to-end pin of the removed-flag path - same exit code as -dp (2), and the
        // stderr message names the replacement instead of picocli's misleading duplicated
        // --standard error from the "-s s" POSIX cluster.
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", "/tmp", "-ss", "adam"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("-ss / --substandard was removed"));
        assertTrue(cap.errAsString().contains("--metadata-products"));
    }


    @Test
    void run_removedSdtmVersionOption_returns2NamingTheReplacement() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", "/tmp", "-sdtmv", "3-3"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("-sdtmv / --sdtm-version was removed"));
        assertTrue(cap.errAsString().contains("--metadata-products"));
    }


    @Test
    void run_oldDatasetPathOption_removed_returns2() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-dp", "/tmp/x.xpt"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("-dp / --dataset-path was removed"));
    }


    /**
     * F-cli-03. {@code --max-errors-per-rule} used to accept ANY string containing digits, because
     * the parse used {@code find()} rather than {@code matches()} over {@code -?\\d+}:
     * {@code -me v2.1} silently capped at 2. The cap decides how many findings per rule are
     * materialised, so a typo changed the reported result with nothing said.
     */
    @Test
    void maxErrorsPerRule_aTokenThatMerelyContainsDigits_isAUsageError() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", "/tmp", "-me", "v2.1"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("--max-errors-per-rule expects an integer"),
                cap.errAsString());
        assertTrue(cap.errAsString().contains("v2.1"), cap.errAsString());
    }


    /** F-cli-03. A negative cap has no meaning and used to be accepted from the tuple form. */
    @Test
    void maxErrorsPerRule_negativeCap_isAUsageError() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", "/tmp", "-me", "(-3, True)"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("must not be negative"), cap.errAsString());
    }


    /**
     * ⚑ Rewritten (F-cli-04). This case used to assert that a non-existent {@code -d} escapes
     * {@code CdiscValidate.run} as an {@code IOException} — i.e. it pinned a raw stack trace out of
     * {@code main} for a plain user typo, contradicting run()'s own comment that the data library /
     * define.xml existence pre-checks "own the user-visible Error: … stderr text and the
     * exit-code-2 contract that callers and tests rely on". Only {@code -dxp} had such a check. It
     * now behaves like {@code -dxp}: one stderr line and exit 2.
     */
    @Test
    void run_dataPathNotFound_isAUsageErrorNamingThePath() throws Exception
    {
        Path missing = tempDir.resolve("does-not-exist");

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", missing.toString()
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("Error: data library not found: "),
                cap.errAsString());
        assertTrue(cap.errAsString().contains(missing.toAbsolutePath().toString()),
                cap.errAsString());
    }


    @Test
    void run_defineXmlNotFound_alone_returns2() throws Exception
    {
        Path bogus = tempDir.resolve("no-such-define.xml");

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-dxp", bogus.toString()
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("define.xml not found"));
    }


    @Test
    void run_defineXmlNotFound_withData_returns2() throws Exception
    {
        Path source = makeEmptyFolder();
        Path bogus = tempDir.resolve("no-define.xml");

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-dxp", bogus.toString()
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("define.xml not found"));
    }


    @Test
    void run_emptyLibrary_returns2() throws Exception
    {
        Path empty = makeEmptyFolder();
        Path runtime = tempDir.resolve("rt.csv");

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", empty.toString(), "-o", tempDir.resolve("rep.json").toString(),
                "--runtime-report", runtime.toString(), "--rules-dir", tempDir.toString()
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("library contains no datasets")
                || cap.errAsString().contains("--dataset filter"));
    }


    @Test
    void run_emptyLibraryWithDatasetFilter_returns2() throws Exception
    {
        Path empty = makeEmptyFolder();

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", empty.toString(), "-ds", "DM", "-o", tempDir.resolve("rep.json").toString(),
                "--rules-dir", tempDir.toString()
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(
                cap.errAsString().contains("filter") || cap.errAsString().contains("no datasets"));
    }


    @Test
    void run_libraryWithDatasets_noRulesAvailable_returns2() throws Exception
    {
        // Folder with two CSVs → loadDatasets succeeds. Empty rules-dir → the selection
        // resolves to zero packages, so the R3 selection guard fails the run before
        // loadRules is ever reached.
        Path source = makeSourceFolderWithCsv();
        Path emptyRules = makeEmptyFolder();

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", tempDir.resolve("rep.json").toString(),
                "--rules-dir", emptyRules.toString()
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("No rule package selected"), cap.errAsString());
    }


    @Test
    void run_endToEnd_adamStandardKind_writesReport() throws Exception
    {
        // Different code-path: ADaM standard takes a different branch through
        // buildProvider (fetches adamct rather than sdtmct). The validation result itself
        // doesn't matter — the test exercises StandardKind.ADAM, which is otherwise unreached.
        Path source = makeSourceFolderWithCsv();
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-a-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-adamig-1-3.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-A-001"},
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        Path report = tempDir.resolve("ar.json");

        Captured cap = capture();
        // R3: a run must name its rule package. Without -rp this case stopped at the
        // selection guard (exit 2, "No rule package selected") and never reached the path
        // its name claims.
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", report.toString(), "-rp", "adamig-1-3", "-mp",
                "adam/adamig-1-3", "--rules-dir", rulesDir.toString()
        }, cap.out, cap.err);

        assertEquals(0, rc, cap.errAsString());
        assertTrue(Files.exists(report), "JSON report must be written");
        // The report's conformance header is what proves the ADaM branch ran.
        JsonNode conformance = MAPPER.readTree(report.toFile()).path("Conformance_Details");
        assertEquals("ADAMIG", conformance.path("Standard").asText());
        assertEquals("V1.3", conformance.path("Version").asText());
    }


    /**
     * PLAN-define-ct-evaluation T1-10 (a), review round 1 L4: a dataset run (no {@code -vx})
     * against an OLD-FORMAT store aborts before any rule runs — exit 2, no report — naming the
     * store's format and this surface's remedy ({@code --seed-cache}, without
     * {@code --seed-overwrite}, which an old store does not need).
     */
    @Test
    void aDatasetRunOnAnOldFormatStore_abortsNamingTheSeedCacheRemedy() throws Exception
    {
        Path source = makeSourceFolderWithCsv();
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-TEST-001"},
                      "Sensitivity": "Record",
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        // The package DECLARES its standard, so the run has a product to resolve against the
        // store and reaches the store itself (no -mp: that path has its own abort, engine L4).
        new net.cumba.corej.core.RulePackageManifest("test",
                List.of(new net.cumba.corej.core.RulePackageManifest.Entry(
                        rulesFile.getFileName().toString(), "CDISC", "sdtmig", "3-4", 1,
                        List.of(new net.cumba.corej.core.model.StandardRef("sdtmig/3-4",
                                net.cumba.corej.core.model.StandardRef.Role.PRIMARY)))))
                                        .writeTo(rulesDir);
        Path old = CdiscValidateDefineXmlTest.store(tempDir);
        CdiscValidateSeedCacheTest.relabelFormatVersion(old, 1);
        Path report = tempDir.resolve("old-store.json");

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", report.toString(), "-rp", "sdtmig-3-4",
                "--rules-dir", rulesDir.toString(), "-ca", old.toString()
        }, cap.out, cap.err);

        assertEquals(2, rc, cap.errAsString());
        assertFalse(Files.exists(report), "no report is written for an aborted run");
        String err = cap.errAsString();
        assertTrue(err.contains("is format 1"), err);
        assertTrue(err.contains("--seed-cache"), err);
        assertFalse(err.contains("--seed-overwrite"), err);
    }


    /**
     * Review round 2 (M-MP), made DISCRIMINATING in round 3 (L1): the {@code -mp} pre-check and the
     * resolution read the store the RUN resolves ({@code -ca} first, then the ambient
     * configuration), not {@code ConfiguredProductCatalogue.configured()}. The whole-invocation
     * form of this test passed with the fix reverted, because
     * {@code applyMetadataStoreConfiguration} publishes {@code -ca} into the very property tier the
     * old call read - so this drives {@code resolveMetadataProducts} DIRECTLY, with the property
     * tier pointing at an old-format store and {@code -ca} at a store of this format. Measured red
     * with the two calls reverted to {@code configured()} / {@code resolveAllConfigured(tokens)}
     * (§11.6).
     */
    @Test
    void resolveMetadataProducts_readsTheExplicitStoreNotTheAmbientOne() throws Exception
    {
        Path explicit = CdiscValidateDefineXmlTest.store(tempDir);
        Path ambient = Files.copy(explicit, tempDir.resolve("ambient-old.zip"));
        CdiscValidateSeedCacheTest.relabelFormatVersion(ambient, 1);
        String key = net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY;
        String saved = System.getProperty(key);
        System.setProperty(key, ambient.toString());
        try
        {
            CdiscValidate.Args withCa = CdiscValidate.Args.parse(new String[]
            {
                    "-d", tempDir.toString(), "-mp", "3-4", "-ca", explicit.toString()
            });
            // A SHORT token against the explicit store: resolves there, and is not vetoed by
            // the ambient old-format store (neither the pre-check nor the resolution reads it).
            assertEquals(List.of("standards/sdtmig/3-4"),
                    CdiscValidate.resolveMetadataProducts(withCa));

            // The same token with NO -ca reads the ambient store and names its format.
            CdiscValidate.Args ambientOnly = CdiscValidate.Args.parse(new String[]
            {
                    "-d", tempDir.toString(), "-mp", "3-4"
            });
            CdiscValidate.UsageException veto = assertThrows(CdiscValidate.UsageException.class,
                    () -> CdiscValidate.resolveMetadataProducts(ambientOnly));
            assertTrue(veto.getMessage().contains("is format 1"), veto.getMessage());
            assertTrue(veto.getMessage().contains("--seed-cache"), veto.getMessage());
        }
        finally
        {
            if (saved == null)
            {
                System.clearProperty(key);
            }
            else
            {
                System.setProperty(key, saved);
            }
        }
    }


    @Test
    void run_endToEnd_minimalRulePackage_writesReportAndRuntimeCsv() throws Exception
    {
        Path source = makeSourceFolderWithCsv();
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-TEST-001"},
                      "Sensitivity": "Record",
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);
        Path report = tempDir.resolve("rep.json");
        Path runtime = tempDir.resolve("rep.runtime.csv");

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", report.toString(), "-rp", "sdtmig-3-4", "-mp",
                "sdtmig/3-4", "--rules-dir", rulesDir.toString()
        }, cap.out, cap.err);

        // Successful run: rc 0 and the report + runtime CSV are written.
        assertEquals(0, rc);
        assertTrue(Files.exists(report), "JSON report must be written");
        assertTrue(Files.exists(runtime), "runtime CSV must be written");
        String runtimeContent = Files.readString(runtime, StandardCharsets.UTF_8);
        assertTrue(runtimeContent.startsWith("domain,fileName,rowCount,columnCount,coreId,"));
        // Every rule execution the engine reports becomes one row under the header.
        assertTrue(runtimeContent.lines().skip(1).anyMatch(l -> l.contains(",CORE-TEST-001,")),
                runtimeContent);
        // The per-dataset sibling: header, then one row per validated dataset.
        Path perDataset = tempDir.resolve("rep.runtime-datasets.csv");
        assertTrue(Files.exists(perDataset), "per-dataset runtime CSV must be written");
        List<String> rows = Files.readAllLines(perDataset, StandardCharsets.UTF_8);
        assertEquals("domain,fileName,runtimeMs,rulesExecuted,findings", rows.get(0));
        assertTrue(rows.stream().skip(1).anyMatch(l -> l.matches("DM,dm\\.csv,\\d+,\\d+,\\d+")),
                rows.toString());
    }


    /**
     * {@code PLAN-corej-engine-cdash-metadata} P5 (C-17, CE-Q3 (a)): {@code --dataset-domain
     * AE_EXPORT=AE} declares the CDISC domain of a CDASH export whose name is not its domain code
     * and that has no {@code DOMAIN} column, so the rules scoped to {@code AE} run on it and
     * {@code --TERM} is {@code AETERM}. Without the option the export is what its name says: no AE
     * rule runs. Red-first: before P5 the option did not exist (exit 2, unknown option).
     */
    @Test
    void run_endToEnd_datasetDomainAlias_runsTheDomainsRulesOnTheExport() throws Exception
    {
        Path source = Files.createDirectory(tempDir.resolve("cdash-" + System.nanoTime()));
        Files.writeString(source.resolve("ae_export.csv"),
                "STUDYID,SUBJID,AETERM\nS1,001,HEADACHE\nS1,002,NAUSEA\nS1,003,FEVER\n");
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-alias-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "a1": {
                      "Core": {"Id": "CORE-TEST-ALIAS"},
                      "Scope": {"Domains": {"Include": ["AE"]}},
                      "Check": {"expression": "AETERM == \\"NAUSEA\\""}
                    },
                    "a2": {
                      "Core": {"Id": "CORE-TEST-ALIAS-DASH"},
                      "Scope": {"Domains": {"Include": ["ALL"]}},
                      "Check": {"expression": "--TERM == \\"NAUSEA\\""}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        Path aliased = tempDir.resolve("aliased.json");
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", aliased.toString(), "-rp", "sdtmig-3-4", "-mp",
                "sdtmig/3-4", "--rules-dir", rulesDir.toString(), "--runtime-report",
                tempDir.resolve("aliased.runtime.csv").toString(), "--dataset-domain",
                "AE_EXPORT=AE"
        }, cap.out, cap.err);
        assertEquals(0, rc, cap.errAsString());
        assertEquals(1, issueRows(aliased, "CORE-TEST-ALIAS", "ae_export.csv"),
                "the AE-scoped rule ran on the aliased export and flagged the NAUSEA row");
        assertEquals(1, issueRows(aliased, "CORE-TEST-ALIAS-DASH", "ae_export.csv"),
                "--TERM resolved to AETERM");

        Path plain = tempDir.resolve("plain.json");
        Captured plainCap = capture();
        assertEquals(0, OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", plain.toString(), "-rp", "sdtmig-3-4", "-mp",
                "sdtmig/3-4", "--rules-dir", rulesDir.toString(), "--runtime-report",
                tempDir.resolve("plain.runtime.csv").toString()
        }, plainCap.out, plainCap.err), plainCap.errAsString());
        assertEquals(0, issueRows(plain, "CORE-TEST-ALIAS", "ae_export.csv"),
                "control: without the alias AE_EXPORT is no AE dataset");
        assertEquals(0, issueRows(plain, "CORE-TEST-ALIAS-DASH", "ae_export.csv"));
    }


    /**
     * {@code PLAN-corej-engine-cdash-dates-scenarios} P1 (C-8, DS-D13):
     * {@code --date-unknown-token} carries the run's sponsor convention to the collected-date
     * reader — {@code UNK-JAN-2020} is a partial date under the default day tokens {@code {UN,
     * UNK}} and unreadable when the run declares {@code day=UN}, so the same rule flags it in one
     * run and not in the other.
     */
    @Test
    void run_endToEnd_dateUnknownToken_isTheRunsConvention() throws Exception
    {
        Path source = Files.createDirectory(tempDir.resolve("cdash-dates-" + System.nanoTime()));
        Files.writeString(source.resolve("mb.csv"),
                "STUDYID,DOMAIN,SUBJID,MBDAT\nS1,MB,001,UNK-JAN-2020\nS1,MB,002,15-JAN-2020\n");
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-dates-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "p1": {
                      "Core": {"Id": "CORE-TEST-PARTIAL"},
                      "Scope": {"Domains": {"Include": ["MB"]}},
                      "Check": {"expression":
                        "is_partial_date(MBDAT, format=\\"DD-MON-YYYY\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        Path lenient = tempDir.resolve("lenient.json");
        Captured cap = capture();
        assertEquals(0, OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", lenient.toString(), "-rp", "sdtmig-3-4", "-mp",
                "sdtmig/3-4", "--rules-dir", rulesDir.toString(), "--runtime-report",
                tempDir.resolve("lenient.runtime.csv").toString()
        }, cap.out, cap.err), cap.errAsString());
        assertEquals(1, issueRows(lenient, "CORE-TEST-PARTIAL", "mb.csv"),
                "UNK is a default day token: UNK-JAN-2020 is partial");

        Path strict = tempDir.resolve("strict.json");
        Captured strictCap = capture();
        assertEquals(0, OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", strict.toString(), "-rp", "sdtmig-3-4", "-mp",
                "sdtmig/3-4", "--rules-dir", rulesDir.toString(), "--runtime-report",
                tempDir.resolve("strict.runtime.csv").toString(), "--date-unknown-token", "day=UN"
        }, strictCap.out, strictCap.err), strictCap.errAsString());
        assertEquals(0, issueRows(strict, "CORE-TEST-PARTIAL", "mb.csv"),
                "with day=UN the value is unreadable, so it is no partial date");
    }


    /**
     * P1 (C-8): an unknown part or an unusable token is a usage error naming the option, exit 2.
     */
    @Test
    void run_dateUnknownTokenMalformed_returns2() throws Exception
    {
        for (String bad : new String[]
        {
                "week=UN", "day=U-N"
        })
        {
            Captured cap = capture();
            int rc = OfflineCli.run(new String[]
            {
                    "-d", "/tmp", "--date-unknown-token", bad
            }, cap.out, cap.err);
            assertEquals(2, rc, bad);
            assertTrue(cap.errAsString().contains("--date-unknown-token"), cap.errAsString());
        }
    }


    /**
     * E9b T2 review L2: {@code --date-unknown-token} is repeatable, and a part named again ADDS its
     * tokens (a part's tokens are a set) — picocli's map option kept only the last value of a
     * repeated part. A part's name is matched ignoring case, as the engine reads it.
     */
    @Test
    void dateUnknownToken_aRepeatedPartMergesItsTokens()
    {
        CdiscValidate.Args a = CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "--date-unknown-token", "day=UNK", "--date-unknown-token", "DAY=UN",
                "--date-unknown-token", "month=UNK,UNKN"
        });
        net.cumba.corej.core.expr.eval.CollectedDateTokens tokens = CdiscValidate
                .collectedDateTokens(a.dateUnknownTokens);
        // a part's tokens are a set (their order is not part of the contract)
        assertEquals(java.util.Set.of("UNK", "UN"), tokens.day(), "day: both values, merged");
        assertEquals(java.util.Set.of("UNK", "UNKN"), tokens.month());
        assertEquals(net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT.year(),
                tokens.year(), "a part not named keeps its default");
    }


    /**
     * {@code PLAN-corej-engine-pack-l-gaps} P6 (G-511, EP-Q1 (a)): {@code --date-month-names} and
     * {@code --date-layout} carry the study's declared collected-date convention to the reader —
     * {@code 15-ENE-2020} (a Spanish month) and {@code 15.01.2020} are unreadable under the house
     * convention and valid dates once the run declares the Spanish table and the layout, so the
     * same rule reports them in one run and not in the other; a layout the run did not declare
     * stays reported.
     */
    @Test
    void run_endToEnd_dateMonthNamesAndLayout_areTheRunsConvention() throws Exception
    {
        Path source = Files.createDirectory(tempDir.resolve("cdash-conv-" + System.nanoTime()));
        Files.writeString(source.resolve("mb.csv"),
                "STUDYID,DOMAIN,SUBJID,MBDAT\n"
                        + "S1,MB,001,15-ENE-2020\nS1,MB,002,15.01.2020\nS1,MB,003,15-JAN-2020\n"
                        + "S1,MB,004,15/01/2020\n");
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-conv-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "p1": {
                      "Core": {"Id": "CORE-TEST-UNREADABLE"},
                      "Scope": {"Domains": {"Include": ["MB"]}},
                      "Check": {"expression":
                        "not empty(MBDAT) and not is_valid_date(MBDAT, format=\\"DD-MON-YYYY\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        Path house = tempDir.resolve("house.json");
        Captured cap = capture();
        assertEquals(0, OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", house.toString(), "-rp", "sdtmig-3-4", "-mp",
                "sdtmig/3-4", "--rules-dir", rulesDir.toString(), "--runtime-report",
                tempDir.resolve("house.runtime.csv").toString()
        }, cap.out, cap.err), cap.errAsString());
        assertEquals(3, issueRows(house, "CORE-TEST-UNREADABLE", "mb.csv"),
                "undeclared, only 15-JAN-2020 is a date of the house convention");

        Path declared = tempDir.resolve("declared.json");
        Captured declaredCap = capture();
        assertEquals(0, OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", declared.toString(), "-rp", "sdtmig-3-4", "-mp",
                "sdtmig/3-4", "--rules-dir", rulesDir.toString(), "--runtime-report",
                tempDir.resolve("declared.runtime.csv").toString(), "--date-month-names",
                "ENE,FEB,MAR,ABR,MAY,JUN,JUL,AGO,SEP,OCT,NOV,DIC", "--date-layout", "DD.MM.YYYY"
        }, declaredCap.out, declaredCap.err), declaredCap.errAsString());
        assertEquals(1, issueRows(declared, "CORE-TEST-UNREADABLE", "mb.csv"),
                "declared, only 15/01/2020 (a layout the run did not declare) is unreadable");
    }


    /**
     * P6 (G-511): a month table of another size, a name naming two months, or a layout outside the
     * vocabulary is a usage error naming the option, exit 2.
     */
    @Test
    void run_dateMonthNamesOrLayoutMalformed_returns2() throws Exception
    {
        for (String[] bad : new String[][]
        {
                {
                        "--date-month-names", "ENE,FEB,MAR"
                },
                {
                        "--date-month-names", "ENE,FEB,MAR,ABR,MAY,JUN,JUL,AGO,SEP,OCT,DIC,NOV"
                },
                {
                        "--date-layout", "DD-MM-YY"
                },
                {
                        "--date-layout", "DD MM YYYY"
                }
        })
        {
            Captured cap = capture();
            int rc = OfflineCli.run(new String[]
            {
                    "-d", "/tmp", bad[0], bad[1]
            }, cap.out, cap.err);
            assertEquals(2, rc, String.join(" ", bad));
            assertTrue(cap.errAsString().contains(bad[0]), cap.errAsString());
        }
        Captured cap = capture();
        assertEquals(2, OfflineCli.run(new String[]
        {
                "-d", "/tmp", "--date-unknown-token", "day=N/K", "--date-layout", "DD/MM/YYYY"
        }, cap.out, cap.err), "a token holding a declared separator could not be delimited");
        assertTrue(cap.errAsString().contains("--date-layout"), cap.errAsString());
    }


    /**
     * P6 (G-511): one {@code --date-month-names} occurrence is one table (picocli never runs two
     * tables together), the convention keeps the tokens of {@code --date-unknown-token}, and the
     * layouts follow in the order given.
     */
    @Test
    void dateMonthNames_oneOccurrenceIsOneTable()
    {
        CdiscValidate.Args a = CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "--date-unknown-token", "day=UN", "--date-month-names",
                "ene,feb,mar,abr,may,jun,jul,ago,sep,oct,nov,dic", "--date-month-names",
                "JAN,FEB,MÄR,APR,MAI,JUN,JUL,AUG,SEP,OKT,NOV,DEZ", "--date-layout", "dd.mm.yyyy",
                "--date-layout", "YYYY/MM/DD"
        });
        net.cumba.corej.core.expr.eval.CollectedDateTokens c = CdiscValidate
                .collectedDateConvention(a);
        assertEquals(java.util.Set.of("UN"), c.day());
        assertEquals(List.of(
                List.of("ENE", "FEB", "MAR", "ABR", "MAY", "JUN", "JUL", "AGO", "SEP", "OCT", "NOV",
                        "DIC"),
                List.of("JAN", "FEB", "MÄR", "APR", "MAI", "JUN", "JUL", "AUG", "SEP", "OKT", "NOV",
                        "DEZ")),
                c.monthNames());
        assertEquals(List.of("DD.MM.YYYY", "YYYY/MM/DD"), c.layouts().stream()
                .map(net.cumba.corej.core.expr.eval.CollectedDateLayout::spelling).toList());
        assertEquals(net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT,
                CdiscValidate.collectedDateConvention(CdiscValidate.Args.parse(new String[]
                {
                        "-d", "/tmp"
                })), "undeclared: the house convention");
    }


    /**
     * The twin of E9b L2 on {@code --dataset-domain}: the same dataset named twice with two domains
     * is a usage error — picocli's map option kept the last silently, so the builder's conflict
     * check never saw the first.
     */
    @Test
    void run_datasetDomainTheSameNameTwiceWithTwoDomains_returns2() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", "/tmp", "--dataset-domain", "AE_EXPORT=AE", "--dataset-domain", "AE_EXPORT=CM"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("AE_EXPORT") && cap.errAsString().contains("CM"),
                cap.errAsString());
    }


    /**
     * {@code PLAN-corej-engine-cdash-scenarios} P2 (C-11, DS-D2): a {@code --cdash-scenario} value
     * that is no {@code DOMAIN:SCENARIO} is a usage error naming the option, exit 2.
     */
    @Test
    void run_cdashScenarioMalformed_returns2() throws Exception
    {
        for (String bad : new String[]
        {
                "LB=Central Processing", "LB=LB:", "LB=:Central Processing"
        })
        {
            Captured cap = capture();
            int rc = OfflineCli.run(new String[]
            {
                    "-d", "/tmp", "--cdash-scenario", bad
            }, cap.out, cap.err);
            assertEquals(2, rc, bad);
            assertTrue(cap.errAsString().contains("--cdash-scenario"), cap.errAsString());
        }
    }


    /**
     * {@code PLAN-corej-engine-cdash-scenarios} pack review L1: one dataset declared into two
     * scenarios by two {@code --cdash-scenario} options is a usage error naming both, exit 2 — the
     * option was collected into a map, which kept the last declaration silently.
     */
    @Test
    void run_cdashScenarioTwiceForOneDataset_returns2NamingBoth() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", "/tmp", "--cdash-scenario", "LB=LB:Central Processing", "--cdash-scenario",
                "LB=LB:Local Processing"
        }, cap.out, cap.err);
        assertEquals(2, rc, cap.errAsString());
        assertTrue(
                cap.errAsString().contains("--cdash-scenario: dataset LB is declared in two"
                        + " CDASH scenarios: LB:Central Processing and LB:Local Processing"),
                cap.errAsString());
    }


    /**
     * P2 (C-11, DS-D5) end to end: a declared scenario on a run that binds no CDASHIG (an SDTMIG
     * package selection) aborts the run before any rule runs, exit 2, naming the declaration —
     * never a silently ignored option.
     */
    @Test
    void run_cdashScenarioOnARunWithoutCdashig_aborts2() throws Exception
    {
        Path source = Files.createDirectory(tempDir.resolve("cdash-sc-" + System.nanoTime()));
        Files.writeString(source.resolve("lb.csv"), "STUDYID,SUBJID,LBREFID\nS1,001,R1\n");
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-sc-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "s1": {
                      "Core": {"Id": "CORE-TEST-SCN"},
                      "Scope": {"Domains": {"Include": ["LB"]}},
                      "Check": {"expression": "not empty(LBREFID)"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", tempDir.resolve("sc.json").toString(), "-rp",
                "sdtmig-3-4", "-mp", "sdtmig/3-4", "--rules-dir", rulesDir.toString(),
                "--cdash-scenario", "LB=LB:Central Processing"
        }, cap.out, cap.err);
        assertEquals(2, rc, cap.errAsString());
        assertTrue(
                cap.errAsString().contains(
                        "--cdash-scenario LB=LB:Central Processing: the run" + " binds no CDASHIG"),
                cap.errAsString());
    }


    /** P5 (C-17): a {@code --dataset-domain} without {@code =DOMAIN} is a usage error, exit 2. */
    @Test
    void run_datasetDomainWithoutADomain_returns2() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", "/tmp", "--dataset-domain", "AE_EXPORT"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("--dataset-domain"), cap.errAsString());
    }


    /** P5 (C-17): one dataset aliased to two domains is a usage error naming it. */
    @Test
    void run_datasetDomainTwoDomainsForOneDataset_returns2() throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", "/tmp", "--dataset-domain", "ae_export=AE", "--dataset-domain", "AE_EXPORT=CM"
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("AE_EXPORT"), cap.errAsString());
    }


    /**
     * PLAN-report-conformance-fields P8: the report's conformance header states the cap the run
     * applied and the engine jar's own version. {@code -me 2} over a rule that flags all three DM
     * rows lists exactly two of them and says {@code "2"} / {@code "True"}; {@code -me 0} says
     * {@code "None"} / {@code "None"}. Unfixed, both limit fields read {@code "None"} always.
     */
    @Test
    void run_endToEnd_reportStatesTheAppliedCapAndTheEngineVersion() throws Exception
    {
        Path source = makeSourceFolderWithCsv();
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-cap-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-TEST-CAP"},
                      "Sensitivity": "Record",
                      "Check": {"expression": "not empty(USUBJID)"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        JsonNode capped = conformanceOfRun(source, rulesDir, "capped", "-me", "2");
        assertEquals("2", capped.path("Issue_Limit_Per_Rule").asText());
        assertEquals("True", capped.path("Issue_Limit_Per_Dataset").asText());
        // Per rule AND per dataset: the source folder holds dm.csv (3 rows) and vs.csv, and each
        // dataset is capped on its own — DM lists exactly 2 of its 3 rows.
        assertEquals(2, issueRows(tempDir.resolve("capped.json"), "CORE-TEST-CAP", "dm.csv"),
                "the cap really applied to the listed DM findings");
        String engine = net.cumba.corej.core.VersionInfo
                .forClass(net.cumba.corej.core.run.StudyValidationService.class).version();
        assertNotEquals("unknown", engine, "CONTROL FAILED: the engine jar is unfiltered");
        assertEquals(engine, capped.path("CORE_Engine_Version").asText());

        JsonNode unlimited = conformanceOfRun(source, rulesDir, "unlimited", "-me", "0");
        assertEquals("None", unlimited.path("Issue_Limit_Per_Rule").asText());
        assertEquals("None", unlimited.path("Issue_Limit_Per_Dataset").asText());
        assertEquals(3, issueRows(tempDir.resolve("unlimited.json"), "CORE-TEST-CAP", "dm.csv"),
                "without a cap every DM row is listed (the fixture flags all three)");
    }


    /**
     * PLAN-report-conformance-fields P14 / R7 (local arm): a run whose Define-XML declares a CT
     * package the run did not use prints the CT declaration mismatch on stderr, beside the
     * dictionary-basis line; a run with no such divergence prints nothing. Before R7 the line was
     * absent on every run.
     */
    @Test
    void run_endToEnd_printsTheCtDeclarationMismatchOnStderr() throws Exception
    {
        Path source = makeSourceFolderWithCsv();
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-ct-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-TEST-CT"},
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);
        // The full VLM fixture (a define the overlay library can open) with ONE addition: a
        // declared CT package the run below will not use.
        // The define library supplier accepts only a path ending in "/define.xml".
        Path define = Files.createDirectory(tempDir.resolve("ct-define")).resolve("define.xml");
        String fixture;
        try (var in = CdiscValidateTest.class.getResourceAsStream("/define/define-vlm-e2e.xml"))
        {
            assertNotNull(in);
            fixture = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String opening = "StandardVersion=\"3.4\">";
        assertTrue(fixture.contains(opening), "fixture shape changed: " + opening);
        Files.writeString(define, fixture.replace(opening, opening + """

                      <def:Standards>
                        <def:Standard OID="STD.CT" Name="CDISC/NCI" Type="CT" PublishingSet="SDTM"
                                      Version="2023-12-15" Status="Final"/>
                      </def:Standards>
                """));

        Captured mismatch = runOffline(source, rulesDir, "ct-mismatch", "-dxp", define.toString(),
                "-ct", "sdtmct-2024-09-27");
        assertTrue(mismatch.errAsString().contains(
                "CT selection: define declares sdtmct-2023-12-15; run used sdtmct-2024-09-27"),
                mismatch.errAsString());

        Captured agreeing = runOffline(source, rulesDir, "ct-agree", "-dxp", define.toString());
        assertFalse(agreeing.errAsString().contains("CT selection:"),
                "declaration and selection agree, so no line: " + agreeing.errAsString());
    }


    /**
     * PLAN-report-conformance-fields T1-3 (owner: warn, keep accepting): the Python-CLI tuple's
     * {@code False} asked for a cumulative cap this engine does not have. The value is still
     * accepted (the cap is 5) and a warning says what will actually happen.
     */
    @Test
    void maxErrorsPerRule_tupleWithFalseFlag_isAcceptedWithAWarning() throws Exception
    {
        Captured warned = capture();
        CdiscValidate.Args parsed = CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "-me", "(5, False)"
        }, warned.err);
        assertEquals(5, parsed.maxErrorsPerRule);
        assertTrue(warned.errAsString().contains("Warning: --max-errors-per-rule (5, False)"),
                warned.errAsString());
        assertTrue(warned.errAsString().contains("per rule and dataset"), warned.errAsString());

        Captured quiet = capture();
        CdiscValidate.Args trueFlag = CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "-me", "(5, True)"
        }, quiet.err);
        assertEquals(5, trueFlag.maxErrorsPerRule);
        assertEquals("", quiet.errAsString(), "True is what the engine does: no warning");

        // Review L1: "(0, False)" asks for no cap at all — nothing is unhonoured, no warning.
        Captured unlimited = capture();
        CdiscValidate.Args noCap = CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "-me", "(0, False)"
        }, unlimited.err);
        assertEquals(0, noCap.maxErrorsPerRule);
        assertEquals("", unlimited.errAsString(), "an unlimited cap has no per-dataset reading");
    }


    /**
     * Runs an offline local validation writing {@code <name>.json} and asserts exit 0.
     *
     * <p>
     * Review rounds 2 and 3 (L2, D1): there is no network-only skip here, nor in any other case of
     * this class. No validation run consults the CDISC Library any more — since
     * PLAN-define-ct-evaluation (T1-8 a) {@code -vx} reads the metadata store like every other
     * check, and only {@code --seed-cache-from-api} calls the Library — and {@link OfflineCli}
     * denies the dictionary and pickle-archive downloads; an expected failure is an exit code, not
     * an exception. A skip-on-exception branch could therefore only have hidden a real engine
     * failure as a SKIP.
     * </p>
     */
    private Captured runOffline(Path source, Path rulesDir, String name, String... extra)
        throws Exception
    {
        List<String> argv = new ArrayList<>(List.of("-d", source.toString(), "-o",
                tempDir.resolve(name + ".json").toString(), "-rp", "sdtmig-3-4", "-mp",
                "sdtmig/3-4", "--rules-dir", rulesDir.toString()));
        argv.addAll(List.of(extra));
        Captured cap = capture();
        int rc = OfflineCli.run(argv.toArray(new String[0]), cap.out, cap.err);
        assertEquals(0, rc, cap.errAsString());
        return cap;
    }


    private JsonNode conformanceOfRun(Path source, Path rulesDir, String name, String... extra)
        throws Exception
    {
        runOffline(source, rulesDir, name, extra);
        Path report = tempDir.resolve(name + ".json");
        assertTrue(Files.exists(report), "JSON report must be written");
        return MAPPER.readTree(report.toFile()).path("Conformance_Details");
    }


    private static long issueRows(Path report, String coreId, String dataset)
        throws java.io.IOException
    {
        long n = 0;
        for (JsonNode row : MAPPER.readTree(report.toFile()).path("Issue_Details"))
        {
            if (coreId.equals(row.path("core_id").asText())
                    && dataset.equalsIgnoreCase(row.path("dataset").asText()))
            {
                n++;
            }
        }
        return n;
    }


    @Test
    void run_endToEnd_includeFilter_excludesEverything() throws Exception
    {
        // Include filter that matches no rule id → "no rules selected" branch.
        Path source = makeSourceFolderWithCsv();
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-x-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-TEST-001"},
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-r", "CORE-NO-MATCH", "-rp", "sdtmig-3-4", "-mp",
                "sdtmig/3-4", "--rules-dir", rulesDir.toString(), "-o",
                tempDir.resolve("include-filter.json").toString()
        }, cap.out, cap.err);

        assertEquals(2, rc);
        // ⚑ A package WAS selected; the include filter then emptied the rule list, so this
        // hits validate()'s rules-empty guard, NOT Phase 1's selection-empty guard.
        assertTrue(cap.errAsString().contains("no rules selected for validation"),
                cap.errAsString());
    }


    @Test
    void run_referenceDataMissing_throwsIOException()
    {
        Path source = pathToFolderWithCsv();

        Captured cap = capture();
        java.io.IOException ex = assertThrows(java.io.IOException.class,
                () -> OfflineCli.run(new String[]
                {
                        "-d", source.toString(), "-rd", tempDir.resolve("nope").toString(),
                        "--rules-dir", tempDir.toString(), "-o",
                        tempDir.resolve("refdata.json").toString()
                }, cap.out, cap.err));
        assertTrue(ex.getMessage().contains("path not found")
                || ex.getMessage().contains("not found"));
    }


    private Path pathToFolderWithCsv()
    {
        try
        {
            return makeSourceFolderWithCsv();
        }
        catch (java.io.IOException ioe)
        {
            throw new AssertionError(ioe);
        }
    }


    @Test
    void run_inlineEqualsValue_acceptedAsArg() throws Exception
    {
        // Inline "--rules-package=x" should parse identically to "--rules-package x".
        // (--standard=sdtmig was the sample until Plan 2 R5 removed the flag.)
        // Help suppresses the rest of the parse: combine with -h so the test stays trivial.
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "--rules-package=cdisc-sdtmig-3-4", "-h"
        }, cap.out, cap.err);

        assertEquals(0, rc);
        assertTrue(cap.outAsString().contains("Usage: CdiscValidate"));
    }


    @Test
    void run_ignoredOption_warningWritten() throws Exception
    {
        // -p / --progress is accepted-but-ignored. It should not abort the parse; with -h the
        // parse still completes and the "Note: ignoring unsupported options" message lands on
        // stderr.
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "--progress", "fancy", "-h"
        }, cap.out, cap.err);

        assertEquals(0, rc);
        // The ignored-options note is only emitted when help is not the sole flag — but the
        // parser still records it. Either branch is acceptable; the parser did not error.
        assertNotEquals("", cap.outAsString());
    }


    // Each case combines parse-only options with -h so the run exits 0 before validation:
    // includeAndExclude: repeating -r / -er must not error
    // datasetFilterCsv: -ds DM,VS,AE (comma-separated list)
    // inlineEqualsLower: -rp=cdisc-sdtmig-3-4 / -t=2 (lowercase inline-equals form)
    @ParameterizedTest(name = "parseOnly_exits0[{0}]")
    @MethodSource("parseOnlyHelpCases")
    void run_parseOnlyOptions_withHelp_exits0(String name, String[] args) throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(args, cap.out, cap.err);

        assertEquals(0, rc);
    }


    private static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> parseOnlyHelpCases()
    {
        return java.util.stream.Stream
                .of(org.junit.jupiter.params.provider.Arguments.of("includeAndExclude", new String[]
                {
                        "-r", "CORE-000001", "-r", "CORE-000002", "-er", "CORE-000003", "-h"
                }), org.junit.jupiter.params.provider.Arguments.of("datasetFilterCsv", new String[]
                {
                        "-ds", "DM,VS,AE", "-h"
                }), org.junit.jupiter.params.provider.Arguments.of("inlineEqualsLower", new String[]
                {
                        "-rp=cdisc-sdtmig-3-4", "-t=2", "-h"
                }));
    }


    @Test
    void run_endToEnd_withReferenceLibrary_writesReport() throws Exception
    {
        // Primary library has DM; reference library has VS (distinct domain).
        // Exercises loadReferenceLibrary, the soft-memoised reference supplier, and the
        // `Phase A2` external-reference registration path in run().
        Path source = makeFolderWith("dm.csv");
        Path refLib = makeFolderWith("vs.csv");

        Path rulesDir = Files.createDirectory(tempDir.resolve("rd-rules-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-RD-001"},
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-rd", refLib.toString(), "-o",
                tempDir.resolve("rd.json").toString(), "-rp", "sdtmig-3-4", "-mp", "sdtmig/3-4",
                "--rules-dir", rulesDir.toString()
        }, cap.out, cap.err);
        assertEquals(0, rc);
        assertTrue(Files.exists(tempDir.resolve("rd.json")));
    }


    @Test
    void run_endToEnd_withReferenceLibrary_duplicateDomainSkipped() throws Exception
    {
        // Primary library has DM and VS; reference library also has DM (same name) → the
        // duplicate-domain path in loadReferenceLibrary is exercised (skip + warn).
        Path source = makeSourceFolderWithCsv();
        Path refLib = makeFolderWith("dm.csv");

        Path rulesDir = Files.createDirectory(tempDir.resolve("rd-dup-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-RD-DUP-001"},
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        Path report = tempDir.resolve("dup.json");

        Captured cap = capture();
        // The report cannot tell a skipped duplicate from a registered one (a reference dataset
        // is never validated, so DM reports from the primary either way). The skip is observable
        // only through StudyValidationService's INFO line, so collect that logger's INFO output.
        // The capture holds the JUL logger (weakly held by the LogManager) for the whole run.
        List<String> serviceInfo;
        int rc;
        try (LoggerCapture serviceLog = LoggerCapture
                .attach(net.cumba.corej.core.run.StudyValidationService.class.getName()))
        {
            // R3: a run must name its rule package. Without -rp this case stopped at the
            // selection guard (exit 2, "No rule package selected") and never reached the path
            // its name claims.
            rc = OfflineCli.run(new String[]
            {
                    "-d", source.toString(), "-rd", refLib.toString(), "-o", report.toString(),
                    "-rp", "sdtmig-3-4", "-mp", "sdtmig/3-4", "--rules-dir", rulesDir.toString()
            }, cap.out, cap.err);
            serviceInfo = infoLines(serviceLog);
        }

        assertEquals(0, rc, cap.errAsString());
        assertTrue(Files.exists(report), "JSON report must be written");
        // ⭐ The discriminating assertion: the duplicate reference DM was SKIPPED, by the
        // duplicate-domain branch of loadReferenceLibrary, and nothing else was.
        List<String> skipped = serviceInfo.stream()
                .filter(l -> l.contains("[reference-data] skipped")).toList();
        assertEquals(1, skipped.size(), () -> "exactly one reference domain must be skipped; INFO "
                + "lines: " + serviceInfo);
        assertTrue(
                skipped.get(0).toUpperCase(Locale.ROOT).contains("SKIPPED DM ")
                        && skipped.get(0).contains("domain already loaded from primary library"),
                () -> "the skip must name DM as already loaded: " + skipped.get(0));
        // The reference library's DM duplicates the primary's and is skipped: DM is validated
        // once, and from the primary library.
        assertEquals(List.of("DM", "VS"), reportedDomains(report).stream().sorted().toList());
        for (JsonNode dataset : MAPPER.readTree(report.toFile()).path("Dataset_Details"))
        {
            assertEquals(source.getFileName(), Path.of(dataset.path("path").asText()).getFileName(),
                    "validated from the primary library: " + dataset);
        }
    }


    @Test
    void run_endToEnd_datasetFilterFiltersOutMember_referenceLane() throws Exception
    {
        // Primary library has DM + VS; -ds DM keeps DM as target, VS becomes an in-library
        // reference. Exercises the references-path in loadDatasets and the
        // `loaded.references()` registration in run().
        Path source = makeSourceFolderWithCsv();

        Path rulesDir = Files.createDirectory(tempDir.resolve("ds-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-DS-001"},
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        Path report = tempDir.resolve("ds.json");

        Captured cap = capture();
        // R3: a run must name its rule package. Without -rp this case stopped at the
        // selection guard (exit 2, "No rule package selected") and never reached the path
        // its name claims.
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-ds", "DM", "-o", report.toString(), "-rp", "sdtmig-3-4",
                "-mp", "sdtmig/3-4", "--rules-dir", rulesDir.toString()
        }, cap.out, cap.err);

        assertEquals(0, rc, cap.errAsString());
        assertTrue(Files.exists(report), "JSON report must be written");
        // VS is only a reference now: DM is the one dataset validated.
        assertEquals(List.of("DM"), reportedDomains(report));
    }


    @Test
    void run_endToEnd_datasetFilterUnmatchedMember_logsWarning() throws Exception
    {
        // -ds NOSUCH → no target matches, library still has DM + VS as references.
        // After the filter rejects everything, run() exits 2 with "filter matched no members".
        Path source = makeSourceFolderWithCsv();

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-ds", "NOSUCH", "-o",
                tempDir.resolve("nm.json").toString(), "--rules-dir", tempDir.toString()
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("filter"));
    }


    @Test
    void run_endToEnd_noOutputFlag_usesDefaultName() throws Exception
    {
        // No -o → defaultOutputName + the runtime-report fallback in resolveRuntimeReportPath
        // (parent-is-null branch when the default name has no parent directory).
        Path source = makeSourceFolderWithCsv();

        Path rulesDir = Files.createDirectory(tempDir.resolve("nout-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-NOOUT-001"},
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        // Change to tempDir for the duration of the run so the default-name file lands there.
        String savedUserDir = System.getProperty("user.dir");
        Path runtime = tempDir.resolve("nout-rt.csv");
        Captured cap = capture();
        int rc;
        try
        {
            System.setProperty("user.dir", tempDir.toString());
            // R3: a run must name its rule package. Without -rp this case stopped at the
            // selection guard (exit 2, "No rule package selected") and never reached the path
            // its name claims.
            // Use --runtime-report to avoid creating a runtime CSV in cwd.
            rc = OfflineCli.run(new String[]
            {
                    "-d", source.toString(), "--runtime-report", runtime.toString(), "-rp",
                    "sdtmig-3-4", "-mp", "sdtmig/3-4", "--rules-dir", rulesDir.toString()
            }, cap.out, cap.err);
        }
        finally
        {
            if (savedUserDir != null)
            {
                System.setProperty("user.dir", savedUserDir);
            }
        }
        // Default name lives at cwd; the file may be in either old or new cwd depending on
        // jvm path resolution. Clean up both before asserting, so a failure leaves no stray
        // report behind — and the count is the proof the default name was used.
        int defaultNamed = deleteDefaultNamedReports(Path.of(savedUserDir))
                + deleteDefaultNamedReports(tempDir);
        assertEquals(0, rc, cap.errAsString());
        assertTrue(Files.exists(runtime), "runtime CSV must be written at --runtime-report");
        assertEquals(1, defaultNamed, "one CORE-Report-<timestamp>.json must be written");
    }


    /**
     * A blank {@code -o} names no file. It used to pass the "--output must name a file" guard
     * (which skipped blank values), and {@code Path.of("").toAbsolutePath()} is the working
     * directory, so its name became the report stem: the report and the runtime CSV landed in the
     * PARENT of the working directory as {@code <cwd-name>.json} / {@code <cwd-name>.runtime.csv} -
     * a path nobody named (found as a stray {@code cumba-corej-cli.json} beside the module). The
     * run is one that succeeds with a real {@code -o}, so only the refusal stops it; it is a usage
     * error, and nothing new appears in the working directory or its parent.
     */
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings =
    {
            "", "  "
    })
    void run_aBlankOutput_isAUsageError_andWritesNothing(String aOutput) throws Exception
    {
        Path source = makeSourceFolderWithCsv();
        Path rulesDir = Files.createDirectory(tempDir.resolve("blank-o-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-BLANKO-001"},
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);

        // The refusal is asserted BEFORE the run, so a lifted refusal fails here with nothing
        // written. Both guards (parse time and resolveOutputBase) ask namesAFile; were it to accept
        // a blank value, the run below would succeed and write reports named after the blank stem
        // into the cwd (for "", the cwd-named report into its parent) - and a pitest minion's cwd
        // is the repository root, not surefire's target/test-cwd: a mutant doing exactly that left
        // the "<two spaces>.json" report and both runtime CSVs in the checkout (2026-11-21).
        assertFalse(CdiscValidate.namesAFile(aOutput),
                "a blank -o must name no file, or the run below writes beside the cwd");

        Path cwd = Path.of("").toAbsolutePath();
        Path parent = cwd.getParent();
        java.util.Set<Path> cwdBefore = listing(cwd);
        java.util.Set<Path> parentBefore = parent != null ? listing(parent) : java.util.Set.of();
        Captured cap = capture();
        int rc;
        java.util.Set<Path> appeared = new java.util.TreeSet<>();
        try
        {
            // no --runtime-report: the runtime CSV is derived from the same (blank) stem
            rc = OfflineCli.run(new String[]
            {
                    "-d", source.toString(), "-rp", "sdtmig-3-4", "-mp", "sdtmig/3-4",
                    "--rules-dir", rulesDir.toString(), "-o", aOutput
            }, cap.out, cap.err);
        }
        finally
        {
            appeared.addAll(listing(cwd));
            appeared.removeAll(cwdBefore);
            if (parent != null)
            {
                java.util.Set<Path> parentNew = listing(parent);
                parentNew.removeAll(parentBefore);
                appeared.addAll(parentNew);
            }
            // clean up only what this run can have written: files named after the cwd's stem
            String stem = cwd.getFileName() != null ? cwd.getFileName().toString() + "." : "";
            for (Path p : appeared)
            {
                if (!stem.isEmpty() && p.getFileName().toString().startsWith(stem)
                        && Files.isRegularFile(p))
                {
                    Files.deleteIfExists(p);
                }
            }
        }
        String stderr = cap.errAsString();
        assertEquals(2, rc, stderr);
        assertTrue(stderr.contains("Error: --output must name a file, not a blank value"), stderr);
        assertEquals(java.util.Set.of(), java.util.Set.copyOf(appeared),
                "a refused -o must write nothing in the working directory or its parent");
    }


    /** The entries of {@code aDir} (not recursive), as a mutable set. */
    private static java.util.Set<Path> listing(Path aDir) throws java.io.IOException
    {
        try (var stream = Files.list(aDir))
        {
            return stream.collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
        }
    }


    /** Deletes every {@code CORE-Report-*.json} in {@code aDir}; returns how many it deleted. */
    private static int deleteDefaultNamedReports(Path aDir) throws java.io.IOException
    {
        int deleted = 0;
        try (var stream = Files.newDirectoryStream(aDir, "CORE-Report-*.json"))
        {
            for (Path p : stream)
            {
                if (Files.deleteIfExists(p))
                {
                    deleted++;
                }
            }
        }
        return deleted;
    }


    /** The {@code domain} of every {@code Dataset_Details} entry of a JSON report, in order. */
    private static List<String> reportedDomains(Path aReport) throws java.io.IOException
    {
        List<String> domains = new ArrayList<>();
        for (JsonNode dataset : MAPPER.readTree(aReport.toFile()).path("Dataset_Details"))
        {
            domains.add(dataset.path("domain").asText());
        }
        return domains;
    }


    @Test
    void run_emptyDataString_throwsIOException()
    {
        // -d "" → resolveLibrary throws "library path is empty". The blank value is deliberately
        // NOT caught by run()'s -d existence pre-check: Path.of("") is the CWD and does exist, so
        // the precise message stays resolveLibrary's. -o is named so the run's runtime CSV lands
        // under @TempDir; without it the CWD-relative default stem is used and the file is left
        // in the working directory (see WorkingDirectoryStaysCleanExtension).
        Captured cap = capture();
        java.io.IOException ex = assertThrows(java.io.IOException.class,
                () -> OfflineCli.run(new String[]
                {
                        "-d", "", "-o", tempDir.resolve("blank.json").toString()
                }, cap.out, cap.err));
        assertTrue(ex.getMessage().contains("empty"));
    }


    @Test
    void run_fileUriScheme_recognisedAsUri() throws Exception
    {
        // A -d "file://..." URI takes the URI branch in resolveLibrary (not the local-path
        // branch). The URI points at a real folder, so the resolution succeeds but later
        // phases short-circuit (empty library or no rules).
        Path source = makeSourceFolderWithCsv();
        String uri = source.toUri().toString();

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", uri, "-o", tempDir.resolve("uri.json").toString(), "--rules-dir",
                tempDir.toString()
        }, cap.out, cap.err);

        // No rules → exit 2 on the R3 selection guard ("No rule package selected").
        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("No rule package selected"), cap.errAsString());
    }


    @Test
    // A whole engine run that kills no mutant another test does not kill (shown by a cold
    // per-mutant diff with and without it): it stays a Surefire test and is left out of Pitest.
    @org.junit.jupiter.api.Tag("pitest-redundant")
    void run_rulesFile_loadsExtraPackage() throws Exception
    {
        // --rules-file points at an explicit JSON; the selection takes the explicit-file
        // branch. -mp is REQUIRED in this shape since V4 (a custom rules file declares no
        // CDISC Library standard); the full-form token resolves with or without a
        // configured pickle cache. Review R-17 gave this test its assertions — it used to
        // assert nothing, with a catch that swallowed the very failure it should have seen.
        Path source = makeSourceFolderWithCsv();
        Path rulesFile = tempDir.resolve("extra-rules.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "x1": {
                      "id": "x1",
                      "Core": {"Id": "CORE-EXTRA-001"},
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        Path report = tempDir.resolve("rf.json");

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "--rules-file", rulesFile.toString(), "-mp", "sdtmig/3-4",
                "-o", report.toString(), "--rules-dir", tempDir.toString()
        }, cap.out, cap.err);

        // The explicit file's rule ran: rc 0 (USUBJID exists in the fixture) and the report
        // was written.
        assertEquals(0, rc, cap.errAsString());
        assertTrue(Files.exists(report), "JSON report must be written");
    }


    @Test
    void run_rulesFileOnly_withoutMetadataProducts_failsAtParseNamingMp() throws Exception
    {
        // V4 (review R-7): a --rules-file-only selection used to pass parsing and die deep
        // inside the run ("The selected rule package(s) declare no CDISC Library standard…").
        // It must fail at PARSE time, exit 2 like every usage error, naming -mp.
        Path source = makeSourceFolderWithCsv();
        Path rulesFile = tempDir.resolve("only-rules.json");
        Files.writeString(rulesFile, "{\"rules\":{}}");

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "--rules-file", rulesFile.toString(), "-o",
                tempDir.resolve("only.json").toString(), "--rules-dir", tempDir.toString()
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("-mp / --metadata-products"), cap.errAsString());
        assertTrue(cap.errAsString().contains("declares no CDISC Library standard"),
                cap.errAsString());
    }


    @Test
    void run_rulesFileMissing_logsWarning_continues() throws Exception
    {
        // --rules-file points at a non-existent JSON; loadRules warns and continues
        // → the selection ends empty, so the run fails with R3's actionable message.
        // ⚑ Plan 2 deliberately did NOT overturn warn-and-continue here: no ruling asked for it.
        // -mp is passed so the V4 parse-time guard (rules files without a package need -mp)
        // does not fire first — this test is about the R3 selection guard, not V4.
        Path source = makeSourceFolderWithCsv();

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "--rules-file",
                tempDir.resolve("not-there.json").toString(), "-mp", "sdtmig/3-4", "-o",
                tempDir.resolve("rfm.json").toString(), "--rules-dir", tempDir.toString()
        }, cap.out, cap.err);

        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("No rule package selected"), cap.errAsString());
    }

    // ⚑ run_templatesRule_loadsFromRulesDir lived here and was removed with its subject
    // (Fix #366): StudyValidationService.loadRules used to load a `rules-templates.json` found in
    // the rules directory unconditionally, ahead of everything the caller selected. That branch is
    // gone — a rule belonging to no package must not run — and this test manufactured the file
    // solely to drive it.


    @Test
    void run_acceptedIgnoredOption_withValue_skipsValue() throws Exception
    {
        // -p / --progress accepts a value; the parser must consume both the flag and its value
        // so subsequent options parse normally. -rr / --raw-report is a flag (no value).
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "--progress", "fancy", "--raw-report", "-h"
        }, cap.out, cap.err);
        assertEquals(0, rc);
        assertTrue(cap.outAsString().contains("Usage: CdiscValidate"));
    }


    // Each case provides one flag+value pair in front of the -h tail.
    // The parser must accept the flag without error; -h exits the run with code 0.
    // -dv 2-1 (define-version, only used at report write)
    // -uc tigcase (use-case)
    // -ct sdtmct-2024-09-27 (CT package)
    // -ft xpt (filetype)
    @ParameterizedTest(name = "flag {0} {1} parses")
    @org.junit.jupiter.params.provider.CsvSource(
    {
            "-dv, 2-1", "-uc, tigcase", "-ct, sdtmct-2024-09-27", "-ft, xpt"
    })
    void run_flagWithValue_parses(String flag, String value) throws Exception
    {
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                flag, value, "-h"
        }, cap.out, cap.err);
        assertEquals(0, rc);
    }


    @Test
    void run_cacheFlag_parses() throws Exception
    {
        // -ca / --cache configures a different ApiCache. Combine with -h to exit before any
        // network call.
        Path cacheDir = Files.createDirectory(tempDir.resolve("cache-" + System.nanoTime()));
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-ca", cacheDir.toString(), "-h"
        }, cap.out, cap.err);
        assertEquals(0, rc);
    }


    @Test
    void argsParse_defaultStderr_usesSystemErr()
    {
        // The single-arg overload defaults err to System.err. Exercise it by parsing an
        // arg array that needs no error reporting.
        // Using reflection avoids exposing the package-private signature in production code.
        try
        {
            Class<?> argsCls = Class.forName(CdiscValidate.class.getName() + "$Args");
            assertNotNull(argsCls, "Args inner class must exist");
            var parse = argsCls.getDeclaredMethod("parse", String[].class);
            parse.setAccessible(true);
            Object parsed = parse.invoke(null, (Object) new String[]
            {
                    "-h"
            });
            assertNotNull(parsed);
        }
        catch (ReflectiveOperationException e)
        {
            throw new AssertionError(e);
        }
    }


    @Test
    void run_ignoredOption_isFlagBranch() throws Exception
    {
        // --raw-report and --custom-standard are tagged as flags (no value). The isFlag()
        // branch in the ignored-options switch fires for them.
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "--raw-report", "--custom-standard", "-h"
        }, cap.out, cap.err);
        assertEquals(0, rc);
    }


    @Test
    void run_ignoredOption_eatsValueAtEnd_doesNotError() throws Exception
    {
        // -e / --encoding takes a value; passing it last with no following token still works
        // — the parser only consumes the value when there is one available.
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-e", "UTF-8", "-h"
        }, cap.out, cap.err);
        assertEquals(0, rc);
    }


    @Test
    void run_inlineEqualsThreads_parses() throws Exception
    {
        // -t=2 inline form takes the inline-value branch in the threads case.
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-t=2", "-h"
        }, cap.out, cap.err);
        assertEquals(0, rc);
    }

    // ⛔ run_endToEnd_withRulesFileAndStandardKindUnknown_noWarning was DELETED (review R-17):
    // it had no assertions, its catch swallowed the failure its invocation actually produces,
    // and the StandardKind.UNKNOWN branch it existed for became unreachable when Plan 2
    // removed -s/-v (no StandardKind reference remains in this module). Its invocation shape
    // (--rules-file only, no -mp) is now pinned by
    // run_rulesFileOnly_withoutMetadataProducts_failsAtParseNamingMp.


    @Test
    void run_endToEnd_explicitDefineXmlMissing_returnsError() throws Exception
    {
        // -d with valid library and a missing -dxp → distinct error branch.
        Path source = makeSourceFolderWithCsv();
        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-dxp", tempDir.resolve("missing-define.xml").toString()
        }, cap.out, cap.err);
        assertEquals(2, rc);
        assertTrue(cap.errAsString().contains("define.xml not found"));
    }

    // ------------------------------------------------------------------
    // FL-a: process-wide state the run publishes, and restores
    // ------------------------------------------------------------------


    /**
     * The runtime CSV is named after the shared output stem, whichever formats are requested and in
     * whatever order: a {@code json-2,json} run writes {@code rep.runtime.csv}, never a name taken
     * from the {@code .v2.json} sibling.
     */
    @Test
    void run_endToEnd_runtimeCsvFollowsTheSharedStemWhenJson2IsListedFirst() throws Exception
    {
        Path source = makeSourceFolderWithCsv();
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-stem-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-TEST-STEM"},
                      "Sensitivity": "Record",
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);
        Path report = tempDir.resolve("rep.json");

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", report.toString(), "-of", "json-2,json", "-rp",
                "sdtmig-3-4", "-mp", "sdtmig/3-4", "--rules-dir", rulesDir.toString()
        }, cap.out, cap.err);

        assertEquals(0, rc, cap.errAsString());
        assertTrue(Files.exists(report), "the v1 report");
        assertTrue(Files.exists(tempDir.resolve("rep.v2.json")), "the v2 report");
        assertTrue(Files.exists(tempDir.resolve("rep.runtime.csv")),
                "the runtime CSV is named after the shared stem");
        assertFalse(Files.exists(tempDir.resolve("rep.v2.runtime.csv")),
                "the runtime CSV name must not follow the json-2 suffix");
    }


    /**
     * F62 (Wf-2): a run that asks for {@code json-2} alone names its runtime CSVs after the shared
     * stem too — {@code -o rep.json -of json2} writes {@code rep.runtime.csv} and
     * {@code rep.runtime-datasets.csv}, as the usage text documents ({@code <output>.runtime.csv}),
     * and never {@code rep.v2.runtime.csv}, a name taken from the {@code .v2.json} report.
     */
    @Test
    void run_endToEnd_runtimeCsvFollowsTheSharedStemForAJson2OnlyRun() throws Exception
    {
        Path source = makeSourceFolderWithCsv();
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-v2only-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, """
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-TEST-STEM"},
                      "Sensitivity": "Record",
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """);
        writeCdiscManifest(rulesDir, rulesFile);
        Path report = tempDir.resolve("rep.json");

        Captured cap = capture();
        int rc = OfflineCli.run(new String[]
        {
                "-d", source.toString(), "-o", report.toString(), "-of", "json2", "-rp",
                "sdtmig-3-4", "-mp", "sdtmig/3-4", "--rules-dir", rulesDir.toString()
        }, cap.out, cap.err);

        assertEquals(0, rc, cap.errAsString());
        assertTrue(Files.exists(tempDir.resolve("rep.v2.json")), "the v2 report");
        assertFalse(Files.exists(report), "json-2 alone writes no v1 report");
        assertTrue(Files.exists(tempDir.resolve("rep.runtime.csv")),
                "the per-rule runtime CSV is named after the shared stem");
        assertTrue(Files.exists(tempDir.resolve("rep.runtime-datasets.csv")),
                "the per-dataset runtime CSV is named after the shared stem");
        assertFalse(Files.exists(tempDir.resolve("rep.v2.runtime.csv")),
                "the per-rule runtime CSV name must not follow the json-2 suffix");
        assertFalse(Files.exists(tempDir.resolve("rep.v2.runtime-datasets.csv")),
                "the per-dataset runtime CSV name must not follow the json-2 suffix");
    }


    /**
     * The {@code -ca} store a run publishes into {@code cdisc.metadata.store} is taken back when
     * the run ends — here one that stops at the data-library pre-check.
     */
    @Test
    void run_thePublishedStoreIsRestoredWhenTheRunEnds() throws Exception
    {
        String key = net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY;
        String saved = System.getProperty(key);
        Path store = Files.writeString(tempDir.resolve("store.zip"), "only its existence is read");
        try
        {
            System.clearProperty(key);
            Captured cap = capture();
            int rc = OfflineCli.run(new String[]
            {
                    "-ca", store.toString(), "-d", tempDir.resolve("no-such-data").toString()
            }, cap.out, cap.err);

            assertEquals(2, rc, cap.errAsString());
            assertTrue(cap.errAsString().contains("Error: data library not found: "),
                    cap.errAsString());
            assertEquals(null, System.getProperty(key),
                    "the run must not leave its -ca behind in the process-wide property");
        }
        finally
        {
            if (saved == null)
            {
                System.clearProperty(key);
            }
            else
            {
                System.setProperty(key, saved);
            }
        }
    }


    /**
     * {@code --define-first} sets the process-wide preference; a run without it leaves it unset.
     */
    @Test
    void run_defineFirstIsSetOnlyWhenRequested() throws Exception
    {
        String key = "corej.defineFirst";
        String saved = System.getProperty(key);
        Path missing = tempDir.resolve("no-such-data");
        try
        {
            System.clearProperty(key);
            Captured plain = capture();
            assertEquals(2, OfflineCli.run(new String[]
            {
                    "-d", missing.toString()
            }, plain.out, plain.err), plain.errAsString());
            assertEquals(null, System.getProperty(key), "not requested, not set");

            Captured requested = capture();
            assertEquals(2, OfflineCli.run(new String[]
            {
                    "--define-first", "-d", missing.toString()
            }, requested.out, requested.err), requested.errAsString());
            assertEquals("true", System.getProperty(key));
        }
        finally
        {
            if (saved == null)
            {
                System.clearProperty(key);
            }
            else
            {
                System.setProperty(key, saved);
            }
        }
    }

    // ---------- fixtures ----------


    /**
     * Writes a {@code packages.json} into {@code rulesDir} mapping
     * {@code (CDISC, standard, version)} to {@code rulesFile}, so the CLI's manifest-driven
     * resolver (family defaults to CDISC) finds the conventional pack. The standard/version are
     * decoded from the {@code rules-<std>-<ver>.json} file name.
     */
    private static void writeCdiscManifest(Path rulesDir, Path rulesFile) throws java.io.IOException
    {
        String n = rulesFile.getFileName().toString();
        String base = n.substring("rules-".length(), n.length() - ".json".length());
        int dash = base.indexOf('-');
        new net.cumba.corej.core.RulePackageManifest("test",
                List.of(new net.cumba.corej.core.RulePackageManifest.Entry(n, "CDISC",
                        base.substring(0, dash), base.substring(dash + 1), 1, List.of())))
                                .writeTo(rulesDir);
    }


    private Path makeEmptyFolder() throws java.io.IOException
    {
        return Files.createDirectory(tempDir.resolve("empty-" + System.nanoTime()));
    }


    private Path makeSourceFolderWithCsv() throws java.io.IOException
    {
        Path folder = Files.createDirectory(tempDir.resolve("src-" + System.nanoTime()));
        try (var in = CdiscValidateTest.class.getResourceAsStream("/dm.csv"))
        {
            assertNotNull(in);
            Files.copy(in, folder.resolve("dm.csv"));
        }
        try (var in = CdiscValidateTest.class.getResourceAsStream("/vs.csv"))
        {
            assertNotNull(in);
            Files.copy(in, folder.resolve("vs.csv"));
        }
        return folder;
    }


    private Path makeFolderWith(String... csvNames) throws java.io.IOException
    {
        Path folder = Files.createDirectory(tempDir.resolve("dir-" + System.nanoTime()));
        for (String name : csvNames)
        {
            try (var in = CdiscValidateTest.class.getResourceAsStream("/" + name))
            {
                assertNotNull(in, "fixture not found: " + name);
                Files.copy(in, folder.resolve(name));
            }
        }
        return folder;
    }


    private static Captured capture()
    {
        return new Captured();
    }

    private static final class Captured
    {

        private final ByteArrayOutputStream outBuf = new ByteArrayOutputStream();

        private final ByteArrayOutputStream errBuf = new ByteArrayOutputStream();

        final PrintStream out = new PrintStream(outBuf, true, StandardCharsets.UTF_8);

        final PrintStream err = new PrintStream(errBuf, true, StandardCharsets.UTF_8);

        String outAsString()
        {
            return outBuf.toString(StandardCharsets.UTF_8);
        }


        String errAsString()
        {
            return errBuf.toString(StandardCharsets.UTF_8);
        }
    }

    /**
     * The INFO-and-above records of a capture, each formatted with its parameters, in order — what
     * a user reads on the console.
     */
    private static List<String> infoLines(LoggerCapture aLog)
    {
        return aLog.records().stream()
                .filter(r -> r.getLevel().intValue() >= java.util.logging.Level.INFO.intValue())
                .map(r -> java.text.MessageFormat.format(String.valueOf(r.getMessage()),
                        r.getParameters()))
                .toList();
    }

}
