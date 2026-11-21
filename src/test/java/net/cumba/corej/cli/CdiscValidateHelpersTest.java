package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.report.LibraryValidator;
import net.cumba.corej.core.report.ReportSections;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the {@code private static} helper methods on {@link CdiscValidate}:
 * {@code buildRemoteRequest}, {@code putIfNotNull}, {@code isRemoteTerminal},
 * {@code formatRuntimeRow}, {@code appendCsv}, and {@code Args.optionName}.
 *
 * <p>
 * These are the methods whose mutants survived the existing suite because they were either never
 * exercised or executed without assertions. Reflection is used (mirroring the existing
 * {@code argsParse_defaultStderr_usesSystemErr} test) so the production methods can stay private.
 * The assertions pin exact return values / map contents so that negate-conditional, empty-return,
 * removed-call and boundary mutants all fail.
 * </p>
 */
@SuppressWarnings("unchecked")
// Two cases here drive CdiscValidate.run(...) for real; the CLI's own defaults are CWD-relative,
// so this class needs the same working-directory guard as every other end-to-end class.
@org.junit.jupiter.api.extension.ExtendWith(WorkingDirectoryStaysCleanExtension.class)
@org.junit.jupiter.api.extension.ExtendWith(HomeStaysCleanExtension.class)
class CdiscValidateHelpersTest
{

    // ------------------------------------------------------------------
    // buildRemoteRequest + putIfNotNull
    // ------------------------------------------------------------------

    /**
     * G-350 V1 / V3: a local run prints the report header's {@code Codetables} note as the
     * {@code Codetables:} line, read from the assembled sections the writers serialise; a header
     * without the note prints none.
     */
    @Test
    void theCodetablesLineComesFromTheAssembledHeader()
    {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("Standard", "SDTMIG");
        assertNull(CdiscValidate.codetablesLine(
                ReportSections.fromExportDocument(Map.of("Conformance_Details", header))));
        header.put("Codetables", "the codetables were read by an older build: re-seed with the"
                + " codetables folder");
        assertEquals(
                "Codetables: the codetables were read by an older build: re-seed with the"
                        + " codetables folder",
                CdiscValidate.codetablesLine(
                        ReportSections.fromExportDocument(Map.of("Conformance_Details", header))));
        // PLAN-engine-corpus-unowned-gaps UG-4 (U-24): the newer-build state the engine's header
        // arm writes is printed as it stands — both revisions, no re-seed remedy
        header.put("Codetables", net.cumba.corej.core.exec.CodetableAnswer.NEWER_READER + "2 > 1)");
        assertEquals(
                "Codetables: the metadata store's codetables were written by a newer build (reader"
                        + " revision 2 > 1)",
                CdiscValidate.codetablesLine(
                        ReportSections.fromExportDocument(Map.of("Conformance_Details", header))));
    }


    @Test
    void buildRemoteRequest_minimal_onlyRequiredAndThreads() throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.ruleThreads = 1;

        Map<String, Object> req = buildRemoteRequest(a, null, List.of());

        // ruleThreads is always present with its value (kills the put-mutation on it). ⚑ Plan 2
        // (R5) removed 'standard' / 'version' from the wire; 'rulesPackages' replaced them and is
        // CONDITIONAL, so its absence is asserted with the other optional keys below.
        assertEquals(1, req.get("ruleThreads"));
        // Optional keys absent when their source is null/empty — putIfNotNull must NOT add them,
        // and the empty-collection guards must NOT add the list/set keys.
        assertFalse(req.containsKey("metadataProducts"));
        assertFalse(req.containsKey("useCase"));
        assertFalse(req.containsKey("defineXmlFilename"));
        assertFalse(req.containsKey("defineVersion"));
        assertFalse(req.containsKey("rulesFilenames"));
        assertFalse(req.containsKey("rulesPackages"));
        assertFalse(req.containsKey("includeRules"));
        assertFalse(req.containsKey("excludeRules"));
        assertFalse(req.containsKey("datasetFilter"));
        // CDC-D2: an undeclared run puts none of the three declaration keys
        assertFalse(req.containsKey("collectedDates"));
        assertFalse(req.containsKey("datasetDomains"));
        assertFalse(req.containsKey("cdashScenarios"));
    }


    /**
     * {@code PLAN-feature-remote-collected-date-convention} P4: each {@code collectedDates} sub-key
     * is put only when declared — a run declaring layouts alone sends no month names and no unknown
     * tokens.
     */
    @Test
    void buildRemoteRequest_collectedDatesCarriesOnlyTheDeclaredParts() throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.ruleThreads = 1;
        a.dateLayouts = new ArrayList<>(List.of("DD.MM.YYYY", "YYYY/MM/DD"));

        Map<String, Object> req = buildRemoteRequest(a, null, List.of());

        assertEquals(Map.of("layouts", List.of("DD.MM.YYYY", "YYYY/MM/DD")),
                req.get("collectedDates"));
        assertFalse(req.containsKey("datasetDomains"));
        assertFalse(req.containsKey("cdashScenarios"));
    }


    /**
     * The unknown-part tokens travel merged per part as the local run reads them: a part named
     * twice adds its tokens, its name case-folded; a part given no token declares none.
     */
    @Test
    void buildRemoteRequest_unknownTokensAreMergedPerPart() throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.ruleThreads = 1;
        a.dateUnknownTokens = new ArrayList<>(List.of("day=UN", "DAY=UNK,UN", "month"));

        Map<String, Object> req = buildRemoteRequest(a, null, List.of());

        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("day", List.of("UN", "UNK"));
        expected.put("month", List.of());
        assertEquals(Map.of("unknownTokens", expected), req.get("collectedDates"));
        assertEquals(List.of("day", "month"),
                List.copyOf(((Map<String, Object>) ((Map<String, Object>) req.get("collectedDates"))
                        .get("unknownTokens")).keySet()));
    }


    /**
     * CDC-D1: the capability each declaring flag needs, in the request's order; none undeclared.
     */
    @Test
    void declaredCapabilities_namesTheCapabilityOfEachFlagUsed()
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        assertTrue(CdiscValidate.declaredCapabilities(a).isEmpty());

        a.cdashScenarios = new ArrayList<>(List.of("LB=LB:Central Processing"));
        a.datasetDomains = new ArrayList<>(List.of("AE_EXPORT=AE"));
        a.dateUnknownTokens = new ArrayList<>(List.of("day=UN"));
        a.dateLayouts = new ArrayList<>(List.of("DD.MM.YYYY"));
        a.dateMonthNames = new ArrayList<>(
                List.of("ENE,FEB,MAR,ABR,MAY,JUN,JUL,AGO,SEP,OCT,NOV,DIC"));
        a.controlledTerminologyPackages = new ArrayList<>(List.of("sdtmct-2024-03-29"));
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("--date-month-names", "collectedDates.monthNames");
        expected.put("--date-layout", "collectedDates.layouts");
        expected.put("--date-unknown-token", "collectedDates.unknownTokens");
        expected.put("--dataset-domain", "datasetDomains");
        expected.put("--cdash-scenario", "cdashScenarios");
        // PLAN-feature-rest-report-surface RS1c (C10): -ct needs the server's ctPackages
        expected.put("-ct", "ctPackages");
        Map<String, String> needed = CdiscValidate.declaredCapabilities(a);
        assertEquals(expected, needed);
        assertEquals(List.copyOf(expected.keySet()), List.copyOf(needed.keySet()));
    }


    /**
     * CDC-D1: a server listing every needed capability is not refused; one that names itself by no
     * service and version is called unnamed in the refusal.
     */
    @Test
    void capabilityRefusal_acceptsAServerListingEveryNeededCapability()
    {
        Map<String, String> needed = Map.of("--dataset-domain", "datasetDomains");
        assertNull(
                CdiscValidate
                        .capabilityRefusal("http://h",
                                new RemoteValidationClient.ServerInfo(200, true, "corej-rest",
                                        "0.6.0", List.of("cdashScenarios", "datasetDomains"), ""),
                                needed));
        assertEquals(
                "the server at http://h (unnamed) does not take --dataset-domain"
                        + " (datasetDomains); run locally or upgrade the server.",
                CdiscValidate.capabilityRefusal("http://h",
                        new RemoteValidationClient.ServerInfo(200, true, "", "", List.of(), ""),
                        needed));
    }


    /**
     * Review finding L-a3: 401, 403 and 407 name the credentials and the body's detail; any other
     * non-200 keeps the CDC-D1 text, its detail not appended.
     */
    @Test
    void capabilityRefusal_aCredentialsStatusNamesTheCredentials_anotherKeepsTheUpgradeText()
    {
        Map<String, String> needed = Map.of("--dataset-domain", "datasetDomains");
        String credentials = "; check the credentials: --remote-token, or --remote-user and"
                + " --remote-password.";
        assertEquals(
                "the server at http://h did not answer GET /api/info (HTTP 401 - expired)"
                        + credentials,
                CdiscValidate.capabilityRefusal("http://h", new RemoteValidationClient.ServerInfo(
                        401, false, "", "", List.of(), "expired"), needed));
        assertEquals("the server at http://h did not answer GET /api/info (HTTP 403)" + credentials,
                CdiscValidate.capabilityRefusal("http://h",
                        new RemoteValidationClient.ServerInfo(403, false, "", "", List.of(), ""),
                        needed));
        assertEquals("the server at http://h did not answer GET /api/info (HTTP 407 - log in);"
                + " a proxy on the way demands its own credentials: check the proxy settings, or"
                + " run locally.",
                CdiscValidate.capabilityRefusal("http://h", new RemoteValidationClient.ServerInfo(
                        407, false, "", "", List.of(), "log in"), needed));
        assertEquals(
                "the server at http://h did not answer GET /api/info (HTTP 500); run locally"
                        + " or upgrade the server.",
                CdiscValidate.capabilityRefusal("http://h", new RemoteValidationClient.ServerInfo(
                        500, false, "", "", List.of(), "boom"), needed));
    }


    @Test
    void buildRemoteRequest_full_allOptionalKeysPopulated() throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.rulesPackages = new ArrayList<>(List.of("cdisc-adamig-1-3"));
        a.metadataProducts = new ArrayList<>(List.of("adam/adamig-1-3", "tig/1-0/adam"));
        a.useCase = "tig";
        a.defineVersion = "2-1";
        a.ruleThreads = 4;
        a.includeRules = new ArrayList<>(List.of("CORE-1", "CORE-2"));
        a.excludeRules = new ArrayList<>(List.of("CORE-9"));
        a.datasets = new java.util.LinkedHashSet<>(List.of("DM", "VS"));

        Map<String, Object> req = buildRemoteRequest(a, "define.xml", List.of("rules.json"));

        assertEquals(List.of("cdisc-adamig-1-3"), req.get("rulesPackages"));
        // -mp travels as the RAW tokens: the server resolves them against ITS cache.
        assertEquals(List.of("adam/adamig-1-3", "tig/1-0/adam"), req.get("metadataProducts"));
        assertEquals("tig", req.get("useCase"));
        assertEquals("define.xml", req.get("defineXmlFilename"));
        assertEquals("2-1", req.get("defineVersion"));
        assertEquals(List.of("rules.json"), req.get("rulesFilenames"));
        assertEquals(4, req.get("ruleThreads"));
        assertEquals(List.of("CORE-1", "CORE-2"), req.get("includeRules"));
        assertEquals(List.of("CORE-9"), req.get("excludeRules"));
        // datasetFilter is materialised as an ArrayList copy of the set, order-preserved.
        assertEquals(List.of("DM", "VS"), req.get("datasetFilter"));
    }


    /**
     * {@code PLAN-feature-rest-report-surface} RS1c (C10): {@code -ct} travels as the request's
     * {@code ctPackages}, the list as given, order kept; without {@code -ct} no key is sent (the
     * request stays what it was) and no capability is needed (no probe).
     */
    @Test
    void buildRemoteRequest_ctPackagesCarriesTheCtListInOrder() throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.ruleThreads = 1;
        assertFalse(buildRemoteRequest(a, null, List.of()).containsKey("ctPackages"));
        assertFalse(CdiscValidate.declaredCapabilities(a).containsKey("-ct"));

        a.controlledTerminologyPackages = new ArrayList<>(
                List.of("sdtmct-2024-03-29", "adamct-2024-03-29"));
        assertEquals(List.of("sdtmct-2024-03-29", "adamct-2024-03-29"),
                buildRemoteRequest(a, null, List.of()).get("ctPackages"));
        assertEquals(Map.of("-ct", "ctPackages"), CdiscValidate.declaredCapabilities(a));
    }


    @Test
    void buildRemoteRequest_emptyCollections_keysOmitted() throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.ruleThreads = 2;
        // includeRules / excludeRules / datasets default to empty — the !isEmpty() guards must
        // skip them. Negating those conditionals would wrongly add empty keys.
        a.includeRules = new ArrayList<>();
        a.excludeRules = new ArrayList<>();
        a.datasets = new java.util.LinkedHashSet<>();

        Map<String, Object> req = buildRemoteRequest(a, null, List.of());

        assertFalse(req.containsKey("includeRules"));
        assertFalse(req.containsKey("excludeRules"));
        assertFalse(req.containsKey("datasetFilter"));
        assertEquals(2, req.get("ruleThreads"));
    }


    @Test
    void buildRemoteRequest_datasetFilterComesFromTheParameterNotArgs() throws Exception
    {
        // Fix #217: in --remote mode the filter carries the -rd complement, so buildRemoteRequest
        // must send what it is handed and must NOT read args.datasets. A mutant restoring the old
        // `new ArrayList<>(args.datasets)` fails both assertions below.
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.ruleThreads = 1;
        a.datasets = new java.util.LinkedHashSet<>(List.of("ADSL", "DM"));

        Map<String, Object> req = buildRemoteRequest(a, null, List.of(), List.of("ADSL"));
        assertEquals(List.of("ADSL"), req.get("datasetFilter"));

        // An empty complement omits the key entirely — it must never be sent as [], which the
        // server reads as "validate everything".
        Map<String, Object> empty = buildRemoteRequest(a, null, List.of(), List.of());
        assertFalse(empty.containsKey("datasetFilter"));
    }


    @Test
    void datasetKey_stripsTheLastExtensionAndUpperCases()
    {
        // Mirrors StudyValidationService.stripExtUpper, so dm.xpt / dm.json / DM all compare equal.
        assertEquals("DM", CdiscValidate.datasetKey("dm.xpt"));
        assertEquals("DM", CdiscValidate.datasetKey("dm.json"));
        assertEquals("DM", CdiscValidate.datasetKey("DM"));
        // Only the LAST dot is a suffix boundary.
        assertEquals("AE.PART1", CdiscValidate.datasetKey("ae.part1.csv"));
        // A leading dot leaves an empty base rather than throwing.
        assertEquals("", CdiscValidate.datasetKey(".xpt"));
    }


    @Test
    void putIfNotNull_addsValueWhenPresent_skipsWhenNull() throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("putIfNotNull", Map.class, String.class,
                Object.class);
        m.setAccessible(true);

        Map<String, Object> map = new LinkedHashMap<>();
        m.invoke(null, map, "k1", "v1");
        assertEquals("v1", map.get("k1"), "non-null value must be inserted");
        assertEquals(1, map.size());

        m.invoke(null, map, "k2", null);
        assertFalse(map.containsKey("k2"), "null value must NOT be inserted");
        assertEquals(1, map.size());
    }

    // ------------------------------------------------------------------
    // isRemoteTerminal
    // ------------------------------------------------------------------


    @Test
    void isRemoteTerminal_trueOnlyForTerminalStatuses() throws Exception
    {
        assertTrue(isRemoteTerminal("SUCCEEDED"));
        assertTrue(isRemoteTerminal("FAILED"));
        assertTrue(isRemoteTerminal("CANCELLED"));
    }


    @Test
    void isRemoteTerminal_falseForNonTerminalStatuses() throws Exception
    {
        assertFalse(isRemoteTerminal("PENDING"));
        assertFalse(isRemoteTerminal("RUNNING"));
        assertFalse(isRemoteTerminal("QUEUED"));
        assertFalse(isRemoteTerminal(""));
    }

    // ------------------------------------------------------------------
    // formatRuntimeRow + appendCsv
    // ------------------------------------------------------------------


    @Test
    void formatRuntimeRow_plainValues_noQuoting() throws Exception
    {
        LibraryValidator.RuntimeEntry e = new LibraryValidator.RuntimeEntry("DM", "dm.csv", 100L, 7,
                "CORE-000001", 250L, RuleExecutionStatus.EXECUTED, 3);

        String row = formatRuntimeRow(e);

        assertEquals("DM,dm.csv,100,7,CORE-000001,250,EXECUTED,3\n", row);
    }


    @Test
    void formatRuntimeRow_nullStatusAndNullStrings_emitEmptyFields() throws Exception
    {
        // appendCsv emits nothing for null; status==null leaves that field blank too.
        LibraryValidator.RuntimeEntry e = new LibraryValidator.RuntimeEntry(null, null, 0L, 0, null,
                0L, null, 0);

        String row = formatRuntimeRow(e);

        assertEquals(",,0,0,,0,,0\n", row);
    }


    @Test
    void formatRuntimeRow_distinctNumericFields_notTransposed() throws Exception
    {
        // Distinct numbers in each numeric slot so a removed/duplicated append is detectable.
        LibraryValidator.RuntimeEntry e = new LibraryValidator.RuntimeEntry("VS", "vs.csv", 11L, 22,
                "CORE-2", 33L, RuleExecutionStatus.SKIPPED, 44);

        String row = formatRuntimeRow(e);

        assertEquals("VS,vs.csv,11,22,CORE-2,33,SKIPPED,44\n", row);
    }


    @Test
    void formatRuntimeRow_commaInField_isQuoted() throws Exception
    {
        LibraryValidator.RuntimeEntry e = new LibraryValidator.RuntimeEntry("DM", "a,b.csv", 1L, 1,
                "CORE,1", 5L, RuleExecutionStatus.ERROR, 1);

        String row = formatRuntimeRow(e);

        // Fields containing a comma must be wrapped in double quotes.
        assertEquals("DM,\"a,b.csv\",1,1,\"CORE,1\",5,ERROR,1\n", row);
    }


    @Test
    void appendCsv_null_appendsNothing() throws Exception
    {
        StringBuilder sb = new StringBuilder("X");
        appendCsv(sb, null);
        assertEquals("X", sb.toString(), "null value must append nothing");
    }


    @Test
    void appendCsv_plain_appendsVerbatim() throws Exception
    {
        StringBuilder sb = new StringBuilder();
        appendCsv(sb, "plain");
        assertEquals("plain", sb.toString(), "value without special chars is appended as-is");
    }


    @Test
    void appendCsv_comma_isQuoted() throws Exception
    {
        StringBuilder sb = new StringBuilder();
        appendCsv(sb, "a,b");
        assertEquals("\"a,b\"", sb.toString());
    }


    @Test
    void appendCsv_embeddedQuote_isDoubledAndWrapped() throws Exception
    {
        StringBuilder sb = new StringBuilder();
        appendCsv(sb, "he said \"hi\"");
        // Each embedded double-quote is doubled, whole value wrapped in quotes.
        assertEquals("\"he said \"\"hi\"\"\"", sb.toString());
    }


    @Test
    void appendCsv_newlineAndCarriageReturn_areQuoted() throws Exception
    {
        StringBuilder lf = new StringBuilder();
        appendCsv(lf, "line1\nline2");
        assertEquals("\"line1\nline2\"", lf.toString(), "embedded LF forces quoting");

        StringBuilder cr = new StringBuilder();
        appendCsv(cr, "line1\rline2");
        assertEquals("\"line1\rline2\"", cr.toString(), "embedded CR forces quoting");
    }

    // ------------------------------------------------------------------
    // Args.optionName
    // ------------------------------------------------------------------


    @Test
    void optionName_stripsInlineValue_andPassesThroughNonOptions() throws Exception
    {
        assertEquals("--standard", optionName("--standard=sdtmig"),
                "inline '=value' must be stripped");
        assertEquals("-s", optionName("-s"), "bare option returned unchanged");
        assertEquals("plain", optionName("plain"), "non-option token returned unchanged");
        assertNull(optionName(null), "null returned unchanged");
        // A '-' that is the first char with no '=' -> token returned whole.
        assertEquals("-x", optionName("-x"));
        // '=' at index 0 with a non-'-' lead: eq>0 is false, so whole token is returned.
        assertEquals("=foo", optionName("=foo"));
    }

    // ------------------------------------------------------------------
    // reflection plumbing
    // ------------------------------------------------------------------


    private static Map<String, Object> buildRemoteRequest(CdiscValidate.Args a, String defineXml,
            List<String> rulesFiles)
        throws Exception
    {
        return buildRemoteRequest(a, defineXml, rulesFiles, new ArrayList<>(a.datasets));
    }


    private static Map<String, Object> buildRemoteRequest(CdiscValidate.Args a, String defineXml,
            List<String> rulesFiles, List<String> datasetFilter)
        throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("buildRemoteRequest",
                CdiscValidate.Args.class, String.class, List.class, List.class);
        m.setAccessible(true);
        return (Map<String, Object>) m.invoke(null, a, defineXml, rulesFiles, datasetFilter);
    }


    private static boolean isRemoteTerminal(String status) throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("isRemoteTerminal", String.class);
        m.setAccessible(true);
        return (boolean) m.invoke(null, status);
    }


    @Test
    void datasetRuntimePathFor_replacesCsvSuffixWithDatasetsSibling() throws Exception
    {
        // The default per-rule path ends in .runtime.csv; the per-dataset sibling appends
        // -datasets.
        assertEquals(Path.of("out", "study.runtime-datasets.csv"),
                datasetRuntimePathFor(Path.of("out", "study.runtime.csv")));
    }


    @Test
    void datasetRuntimePathFor_noCsvSuffix_appendsDatasetsCsv() throws Exception
    {
        assertEquals(Path.of("rt-datasets.csv"), datasetRuntimePathFor(Path.of("rt")));
    }


    private static Path datasetRuntimePathFor(Path runtimePath) throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("datasetRuntimePathFor", Path.class);
        m.setAccessible(true);
        return (Path) m.invoke(null, runtimePath);
    }


    private static String formatRuntimeRow(LibraryValidator.RuntimeEntry e) throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("formatRuntimeRow",
                LibraryValidator.RuntimeEntry.class);
        m.setAccessible(true);
        return (String) m.invoke(null, e);
    }


    private static void appendCsv(StringBuilder sb, String value) throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("appendCsv", StringBuilder.class,
                String.class);
        m.setAccessible(true);
        m.invoke(null, sb, value);
    }

    // ------------------------------------------------------------------
    // resolveMetadataProducts (-mp -> resolved standards/... keys)
    // ------------------------------------------------------------------


    @Test
    void resolveMetadataProducts_fullFormTokenResolvesAgainstAnEmptyCache(
            @org.junit.jupiter.api.io.TempDir Path emptyDir)
        throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.metadataProducts = new ArrayList<>(List.of("adam/adamig-1-3"));
        // A real full-form key resolves whatever the catalogue holds: with a metadata store
        // configured it matches the catalogue key; with no store at all it passes verbatim in
        // full-key form. Either way the resolved key is identical.
        assertEquals(List.of("standards/adam/adamig-1-3"), resolveMetadataProducts(a));
    }


    @Test
    void resolveMetadataProducts_badTokenBecomesAUsageError(
            @org.junit.jupiter.api.io.TempDir Path emptyDir)
        throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        // A token no source publishes stays a usage error in every configuration — with or
        // without a metadata store supplying the catalogue.
        a.metadataProducts = new ArrayList<>(List.of("adamig-9-9"));
        java.lang.reflect.InvocationTargetException ite = assertThrows(
                java.lang.reflect.InvocationTargetException.class,
                () -> resolveMetadataProducts(a));
        // The cause is the CLI's UsageException (exit code 2), naming the offending token.
        assertEquals("UsageException", ite.getCause().getClass().getSimpleName());
        assertTrue(ite.getCause().getMessage().contains("adamig-9-9"), ite.getCause().getMessage());
    }


    @SuppressWarnings("unchecked")
    private static List<String> resolveMetadataProducts(CdiscValidate.Args a) throws Exception
    {
        Class<?> argsCls = Class.forName(CdiscValidate.class.getName() + "$Args");
        Method m = CdiscValidate.class.getDeclaredMethod("resolveMetadataProducts", argsCls);
        m.setAccessible(true);
        return (List<String>) m.invoke(null, a);
    }

    // ------------------------------------------------------------------
    // F3b: catalogue-branch sensitivity - a BARE token whose resolved form
    // differs from its verbatim form, against a fabricated pickle catalogue
    // ------------------------------------------------------------------


    /**
     * Branch-sensitive resolution proof (review finding F3b, re-based onto the store): the token
     * below is a <b>bare</b> product id whose resolved form ({@code standards/zzz/zzztestig-9-9})
     * differs from its verbatim form, and the key it must resolve to exists <b>only</b> in the
     * metadata store fabricated into the temp dir — the empty-catalogue verbatim-passthrough branch
     * cannot resolve a bare token at all. If the catalogue returned empty unconditionally, this
     * test fails with a usage error instead of resolving.
     */
    @Test
    void resolveMetadataProducts_bareTokenResolvesThroughTheCatalogue_notVerbatim(
            @org.junit.jupiter.api.io.TempDir Path dir)
        throws Exception
    {
        Path store = dir.resolve("metadata-cache.zip");
        new net.cumba.cdisc.metadata.store.MetadataStoreWriter().publishedCtPackages(List.of())
                .productCatalogue(
                        List.of("standards/zzz/zzztestig-9-9", "standards/zzz/zzzotherig-1-0"))
                .write(store);
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.metadataProducts = new ArrayList<>(List.of("zzztestig-9-9"));
        String saved = System.getProperty(
                net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY);
        try
        {
            System.setProperty(
                    net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY,
                    store.toString());
            assertEquals(List.of("standards/zzz/zzztestig-9-9"), resolveMetadataProducts(a));
        }
        finally
        {
            if (saved == null)
            {
                System.clearProperty(
                        net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY);
            }
            else
            {
                System.setProperty(
                        net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY,
                        saved);
            }
        }
    }

    // ------------------------------------------------------------------
    // F3a: toParams wiring - parsed -mp tokens must land on the built params
    // ------------------------------------------------------------------


    /**
     * Review finding F3a: nothing exercised the path from CLI args to the built
     * {@link net.cumba.corej.core.run.StudyValidationParams} - deleting the
     * {@code .metadataProducts(resolveMetadataProducts(args))} line in {@code toParams} left the
     * whole suite green. This test reds on exactly that deletion: without the wiring the params
     * carry NO metadata products at all (Plan 2 R5 removed {@code -s}/{@code -v} and with them the
     * implied default), so the list below is empty instead of the two resolved keys.
     */
    @Test
    void toParams_declaredMetadataProducts_landOnTheBuiltParamsInOrder(
            @org.junit.jupiter.api.io.TempDir Path emptyPickleDir)
        throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.data = "/tmp";
        // Full-form tokens resolve in every catalogue configuration (verbatim with no store,
        // identically via the catalogue) - this test pins the WIRING, the catalogue-branch
        // test above pins the resolution.
        a.metadataProducts = new ArrayList<>(List.of("adam/adam-occds-1-1", "adam/adamig-1-3"));

        net.cumba.corej.core.run.StudyValidationParams p = toParams(a);

        assertEquals(List.of("standards/adam/adam-occds-1-1", "standards/adam/adamig-1-3"),
                p.metadataProducts(),
                "declared -mp products must reach StudyValidationParams, resolved, in order");
    }

    // ------------------------------------------------------------------
    // F2: an explicitly named -ca store must outrank an ambient one
    // ------------------------------------------------------------------


    /**
     * Review finding F2 (second half): {@code -ca} used to reach the engine <b>only</b> through the
     * {@code cdisc.metadata.store} system property, which
     * {@link net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory#resolveConfiguredFile}
     * ranks <b>below</b> {@code CDISC_METADATA_STORE} — so an ambient environment variable silently
     * overrode the store the user named, while {@code --help} and the {@code toParams} javadoc both
     * promise the opposite. The fix routes {@code -ca} onto
     * {@code StudyValidationParams.metadataStore()}, the factory's explicit top tier.
     *
     * <p>
     * ⚠ The ambient store configured here is the <b>system property</b>, not the environment
     * variable: a JVM cannot set its own environment, so the property is the only ambient tier a
     * test can install. It sits one rank <em>below</em> the environment variable, so losing to it
     * before the fix implies losing to {@code CDISC_METADATA_STORE} a fortiori — proving the weaker
     * case proves the reported one. (Same argument as the engine-side test in {@code cumba-corej}.)
     * </p>
     */
    @Test
    void toParams_explicitCacheOutranksAnAmbientStore(@org.junit.jupiter.api.io.TempDir Path dir)
        throws Exception
    {
        Path ambient = dir.resolve("ambient-store.zip");
        Path named = dir.resolve("named-store.zip");
        new net.cumba.cdisc.metadata.store.MetadataStoreWriter().publishedCtPackages(List.of())
                .productCatalogue(List.of()).write(ambient);
        new net.cumba.cdisc.metadata.store.MetadataStoreWriter().publishedCtPackages(List.of())
                .productCatalogue(List.of()).write(named);

        CdiscValidate.Args a = new CdiscValidate.Args();
        a.data = "/tmp";
        a.cache = named.toString();

        String key = net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY;
        String saved = System.getProperty(key);
        try
        {
            System.setProperty(key, ambient.toString());
            net.cumba.corej.core.run.StudyValidationParams p = toParams(a);
            // The engine resolves the run's store through exactly this call; asserting on it
            // rather than on the raw field pins the PRECEDENCE, not just the plumbing.
            assertEquals(named.toAbsolutePath(),
                    net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory
                            .resolveConfiguredFile(p.metadataStore()),
                    "the store named by -ca must outrank an ambient one");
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


    private static net.cumba.corej.core.run.StudyValidationParams toParams(CdiscValidate.Args a)
        throws Exception
    {
        Class<?> argsCls = Class.forName(CdiscValidate.class.getName() + "$Args");
        Method m = CdiscValidate.class.getDeclaredMethod("toParams", argsCls,
                net.cumba.datatable.manager.IDataTableManager.class,
                LibraryValidator.RuntimeListener.class);
        m.setAccessible(true);
        return (net.cumba.corej.core.run.StudyValidationParams) m.invoke(null, a,
                new net.cumba.datatable.manager.local.LocalDataTableManager(), null);
    }


    private static String optionName(String token) throws Exception
    {
        Class<?> argsCls = Class.forName(CdiscValidate.class.getName() + "$Args");
        Method m = argsCls.getDeclaredMethod("optionName", String.class);
        m.setAccessible(true);
        return (String) m.invoke(null, token);
    }

    // ------------------------------------------------------------------
    // resolveDefineSubmissionFolder (F-cli-04)
    // ------------------------------------------------------------------


    /**
     * The {@code Requires: folder} submission folder. ⚑ The third case is the fix: a {@code -d}
     * that resolves to nothing used to yield {@code dataPath.getParent()} — so {@code -d
     * study/dta}, a typo for {@code study/data}, handed {@code study/} to the folder rules and the
     * report described a directory the user never named. It now falls through to {@code null},
     * which is the documented default (the define.xml's own parent). {@code run()} rejects a
     * non-existent {@code -d} before this is reached; this is the second line of that defence.
     */
    @Test
    void resolveDefineSubmissionFolder_onlyEverNamesAFolderTheUserGave(
            @org.junit.jupiter.api.io.TempDir Path tmp)
        throws Exception
    {
        Path dataDir = Files.createDirectory(tmp.resolve("data"));
        Path dataFile = Files.writeString(dataDir.resolve("dm.csv"), "USUBJID\n");

        assertNull(resolveDefineSubmissionFolder(null), "no -d: the engine default applies");
        assertNull(resolveDefineSubmissionFolder("https://host/study"), "a URI has no folder");
        assertEquals(dataDir.toAbsolutePath(), resolveDefineSubmissionFolder(dataDir.toString()),
                "a directory is the submission folder");
        assertEquals(dataDir.toAbsolutePath(), resolveDefineSubmissionFolder(dataFile.toString()),
                "a single file contributes its parent");
        assertNull(resolveDefineSubmissionFolder(tmp.resolve("dta").toString()),
                "a path that resolves to nothing must NOT invent its parent as a submission "
                        + "folder — that reported findings against a sibling directory");
    }


    private static @org.jspecify.annotations.Nullable Path resolveDefineSubmissionFolder(
            @org.jspecify.annotations.Nullable String data)
        throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.data = data;
        Method m = CdiscValidate.class.getDeclaredMethod("resolveDefineSubmissionFolder",
                CdiscValidate.Args.class);
        m.setAccessible(true);
        return (Path) m.invoke(null, a);
    }

    // ------------------------------------------------------------------
    // printStoreBasis / withStoreRemedy (PLAN-define-ct-evaluation P4)
    // ------------------------------------------------------------------


    /**
     * A define whose only declaration is one CT package, and a store that holds it — the smallest
     * bound binding; and the same define against no store — the smallest unbound one.
     */
    private static net.cumba.corej.core.run.DefineStoreBinding binding(boolean aWithStore)
        throws java.io.IOException
    {
        Path dir = Files.createTempDirectory("store-basis");
        Path define = Files.writeString(dir.resolve("define.xml"), """
                <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"
                     xmlns:def="http://www.cdisc.org/ns/def/v2.1" FileOID="x" FileType="Snapshot"
                     ODMVersion="1.3.2" CreationDateTime="2026-01-01T00:00:00">
                  <Study OID="ST"><GlobalVariables><StudyName>S</StudyName>
                    <StudyDescription>d</StudyDescription><ProtocolName>p</ProtocolName>
                    </GlobalVariables>
                    <MetaDataVersion OID="MDV" Name="m" def:DefineVersion="2.1.0">
                      <def:Standards>
                        <def:Standard OID="STD.CT" Name="CDISC/NCI" Type="CT" PublishingSet="SDTM"
                                      Version="2024-03-29" Status="Final"/>
                      </def:Standards>
                    </MetaDataVersion></Study></ODM>
                """);
        Path store = dir.resolve("store.zip");
        new net.cumba.cdisc.metadata.store.MetadataStoreWriter()
                .addCtPackage(new net.cumba.cdisc.metadata.store.StoredCtPackage(
                        "sdtmct-2024-03-29", List.of()))
                .publishedCtPackages(List.of("sdtmct-2024-03-29")).productCatalogue(List.of())
                .write(store);
        return net.cumba.corej.core.run.DefineStoreBinding.resolve(define, List.of(),
                aWithStore ? store : null);
    }


    private static String printStoreBasis(net.cumba.corej.core.run.DefineStoreBinding aBinding)
    {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        try (java.io.PrintStream err = new java.io.PrintStream(buffer, true,
                java.nio.charset.StandardCharsets.UTF_8))
        {
            CdiscValidate.printStoreBasis(aBinding, err);
        }
        return buffer.toString(java.nio.charset.StandardCharsets.UTF_8);
    }


    /** Both lines, always — a run with no store must say so where a CLI user looks. */
    @Test
    void printStoreBasis_printsTheCtAndTheLibraryLine_boundOrNot() throws java.io.IOException
    {
        try (net.cumba.corej.core.run.DefineStoreBinding bound = binding(true))
        {
            String err = printStoreBasis(bound);
            assertEquals(2, err.lines().count(), err);
            assertTrue(err.startsWith("CT basis: sdtmct-2024-03-29 ("), err);
            assertTrue(err.contains("\nLibrary basis: store "), err);
        }
        try (net.cumba.corej.core.run.DefineStoreBinding unbound = binding(false))
        {
            String err = printStoreBasis(unbound);
            assertEquals(2, err.lines().count(), err);
            assertTrue(err.startsWith("CT basis: none - no metadata store is configured"), err);
            assertTrue(err.contains("SKIPPED_MISSING_CT"), err);
            assertTrue(err.contains("Library basis: none - no metadata store is configured"), err);
            assertTrue(err.contains("SKIPPED_MISSING_LIBRARY"), err);
        }
    }


    /** T1-10 (m1): the core's message is neutral; this surface appends --seed-cache. */
    @Test
    void withStoreRemedy_appendsTheSeedCacheRemedyOnlyForAnOldFormatStore()
    {
        net.cumba.cdisc.metadata.store.StoreFormatException cause = new net.cumba.cdisc.metadata.store.StoreFormatException(
                Path.of("old.zip"), 3, 4);
        String withRemedy = CdiscValidate.withStoreRemedy(
                new net.cumba.corej.core.run.StudyValidationException(cause.describe(), cause));
        assertTrue(withRemedy.startsWith(cause.describe()), withRemedy);
        assertTrue(withRemedy.contains("--seed-cache"), withRemedy);

        String plain = CdiscValidate.withStoreRemedy(
                new net.cumba.corej.core.run.StudyValidationException("no rules selected"));
        assertEquals("no rules selected", plain, "no remedy for an unrelated operational failure");
    }


    /**
     * 5e last LOW (PLAN-ct-packages-default-and-ts-source): the engine's CT abort keeps "Seed the
     * store with it" for a published-but-unseeded package, so this surface names {@code -ct} and
     * {@code --seed-cache}; for a package no CDISC CT release carries ({@code
     * CtPresence.UNKNOWN_RELEASE}) or a malformed id ({@code CtPresence.MALFORMED_ID}) seeding
     * cannot help, so only {@code -ct} is named.
     */
    @Test
    void withStoreRemedy_namesSeedCacheOnlyWhenSeedingCanHelp()
    {
        String hatch = net.cumba.corej.core.run.CtPresence.CT_FIELD_HATCH
                + " - an explicit selection takes the define's declaration out of play.";
        String unseeded = "The Define-XML declares controlled-terminology package"
                + " 'sdtmct-2023-12-15' (def:Standards), which is not held by the metadata store at"
                + " s.zip. Seed the store with it, or " + hatch;
        String withSeeding = CdiscValidate
                .withStoreRemedy(new net.cumba.corej.core.run.StudyValidationException(unseeded));
        assertTrue(withSeeding.startsWith(unseeded), withSeeding);
        assertTrue(withSeeding.contains("-ct <id>"), withSeeding);
        assertTrue(withSeeding.contains("--seed-cache"), withSeeding);

        String unknown = "The Define-XML declares controlled-terminology package"
                + " 'sdtmct-2023-12-16' (def:Standards), which is not held by the metadata store at"
                + " s.zip; " + net.cumba.corej.core.run.CtPresence.UNKNOWN_RELEASE
                + ". Correct the date, or " + hatch;
        String withoutSeeding = CdiscValidate
                .withStoreRemedy(new net.cumba.corej.core.run.StudyValidationException(unknown));
        assertTrue(withoutSeeding.startsWith(unknown), withoutSeeding);
        assertTrue(withoutSeeding.contains("-ct <id>"), withoutSeeding);
        assertFalse(withoutSeeding.contains("seed"), withoutSeeding);

        String malformed = "The Define-XML declares controlled-terminology package"
                + " 'sdtmct-Draft' (def:Standards), which "
                + net.cumba.corej.core.run.CtPresence.MALFORMED_ID
                + " (expected <family>ct-<yyyy-mm-dd>). Correct the id, or " + hatch;
        String forMalformed = CdiscValidate
                .withStoreRemedy(new net.cumba.corej.core.run.StudyValidationException(malformed));
        assertTrue(forMalformed.startsWith(malformed), forMalformed);
        assertTrue(forMalformed.contains("-ct <id>"), forMalformed);
        assertFalse(forMalformed.contains("seed"), forMalformed);
    }


    /**
     * The production download wiring, asserted without making a request: {@code httpDownloads()}
     * builds a source for each credential-free type and refuses the rest. Without this the seam's
     * production binding would be reachable only from {@code main}, i.e. from nothing the suite
     * runs — the seam would have moved the coverage gap rather than closed it.
     */
    @Test
    void httpDownloads_buildsASourceForEachCredentialFreeTypeAndRefusesTheOthers() throws Exception
    {
        CdiscValidate.DictionaryDownloads downloads = CdiscValidate.httpDownloads();
        for (String type : List.of("medrt", "unii", "neoplasm", "hgnc"))
        {
            assertNotNull(downloads.forType(type), type + " is downloadable without credentials");
        }
        for (String type : List.of("meddra", "whodrug", "loinc", "snomed"))
        {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> downloads.forType(type), type + " needs a licence or an account");
            assertTrue(String.valueOf(ex.getMessage()).contains(type),
                    "the refusal names the type: " + ex.getMessage());
        }
    }


    /**
     * The production pickle-archive wiring, asserted without fetching: {@code httpArchives()}
     * builds an {@code HttpArchivePickleSource} over the repo coordinates it is handed. Same reason
     * as above — without this the production binding is reachable only from {@code main}.
     */
    @Test
    void httpArchives_buildsAnHttpSourceOverTheGivenRepo() throws Exception
    {
        try (net.cumba.cdisc.metadata.store.pickle.PickleSource source = CdiscValidate
                .httpArchives()
                .forRepo("https://example.org/repo.git", null, "resources/cache", null, null))
        {
            assertNotNull(source, "the production seam yields a source");
            assertTrue(
                    source instanceof net.cumba.cdisc.metadata.store.pickle.HttpArchivePickleSource,
                    "and it is the HTTP one: " + source.getClass().getName());
        }
    }


    /**
     * ⭐ <b>The shipped binary's exit-code contract.</b> {@code main} is
     * {@code System.exit(run(args, System.out, System.err))}, so whatever that three-argument
     * overload returns <em>is</em> the process exit status — and it must be the code the run
     * produced, never a constant.
     *
     * <p>
     * ⚠ Why a NON-zero code, and why here. After the offline sweep every one of the 58 end-to-end
     * call sites goes through {@code OfflineCli} and therefore through the six-argument overload;
     * the only case left touching the three-argument one asserted {@code 0} for {@code -h}, which
     * is the value the mutant returns. Rewriting the delegation as {@code run(…); return 0;} was
     * therefore green across the whole suite while making {@code --totally-bogus} exit 0 instead of
     * 2, a failed {@code --install-dictionaries} exit 0 instead of 1, and a missing {@code -d}
     * directory exit 0 instead of 2 — every failure mode of the CLI reported as success to the
     * shell that called it.
     * </p>
     *
     * <p>
     * A usage error is the cheapest non-zero code that reaches this line: {@code Args.parse}
     * rejects the unknown option and returns 2 before any of the three production seams is read, so
     * the case stays offline and instantaneous.
     * </p>
     */
    @Test
    void run_threeArgOverload_propagatesANonZeroExitCode() throws Exception
    {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        int rc = CdiscValidate.run(new String[]
        {
                "--totally-bogus"
        }, new java.io.PrintStream(out, true, java.nio.charset.StandardCharsets.UTF_8),
                new java.io.PrintStream(err, true, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(2, rc,
                "an unrecognised option is a usage error and the process must exit 2, not 0");
        assertTrue(
                err.toString(java.nio.charset.StandardCharsets.UTF_8)
                        .contains("Usage: CdiscValidate [options]"),
                "and the usage banner goes to stderr for a usage error");
    }


    /**
     * {@code -o /} names no file: the output stem of a root has no file name, so the reports were
     * written as {@code .json} (and {@code .runtime.csv}) into the working directory - a path the
     * user never named. It is a usage error now, before anything is read or written (the data
     * directory is empty, so the run without the check stops later at "library contains no
     * datasets").
     */
    @Test
    void run_anOutputThatIsARootDirectory_isAUsageError(@org.junit.jupiter.api.io.TempDir Path aDir)
        throws Exception
    {
        String root = aDir.toAbsolutePath().getRoot().toString();
        // and its siblings (RB8 review L3): "." and a stem that is only a report extension
        for (String output : List.of(root, aDir.resolve(".").toString(),
                aDir.resolve(".json").toString()))
        {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
            int rc = CdiscValidate.run(new String[]
            {
                    "-d", aDir.toString(), "--rules-dir", aDir.toString(), "-o", output
            }, new java.io.PrintStream(out, true, java.nio.charset.StandardCharsets.UTF_8),
                    new java.io.PrintStream(err, true, java.nio.charset.StandardCharsets.UTF_8));
            String stderr = err.toString(java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(2, rc, output + ": " + stderr);
            assertTrue(
                    stderr.contains("Error: --output must name a file") && stderr.contains(output),
                    output + ": " + stderr);
        }
    }


    /**
     * The siblings of {@code -o /} that name no file either (RB8 review L3): {@code .} and
     * {@code ..} wrote {@code
     *
    <dir>
     * /..json}, and a stem that is only a report extension ({@code out/.json}) wrote
     * {@code <parent>/out.json}, outside the directory named.
     */
    @Test
    void namesAFile_refusesWhatLeavesNoReportName()
    {
        // and a blank value: Path.of("") is the working directory, whose name is not a report name;
        // a blank file name or a blank stem before a report extension names no report either
        for (String bad : List.of(".", "..", "out/.", "out/.json", "out/.XLSX", "out/.v2.json", "",
                "  ", "out/  ", "  .json", "out/  .v2.json", "\t.xlsx"))
        {
            assertFalse(CdiscValidate.namesAFile(bad), bad);
        }
        for (String good : List.of("report", "out/report.json", "r.v2.json", ".hidden",
                "out/a.json"))
        {
            assertTrue(CdiscValidate.namesAFile(good), good);
        }
    }


    /**
     * Defence in depth below the parse-time guard: the output stem itself refuses a request that
     * names no file (an explicit blank {@code -o}, or an empty default name), so no caller can
     * resolve the working directory's name as a report stem and write into its parent.
     */
    @Test
    void resolveOutputBase_refusesARequestThatNamesNoFile()
    {
        for (String bad : List.of("", "  ", "out/.json", "."))
        {
            CdiscValidate.UsageException e = assertThrows(CdiscValidate.UsageException.class,
                    () -> CdiscValidate.resolveOutputBase(bad), bad);
            assertTrue(e.getMessage().startsWith("--output must name a file"), e.getMessage());
        }
        Path base = CdiscValidate.resolveOutputBase("out/report.v2.json");
        assertEquals("report", base.getFileName().toString());
        assertEquals(Path.of("out").toAbsolutePath(), base.getParent());
    }


    /**
     * The same overload carries {@code -h} through to the usage banner on <em>out</em> and rc 0.
     *
     * <p>
     * ⚠ Renamed from {@code run_threeArgOverload_delegatesToTheProductionSeams}, which is not what
     * it pins: {@code -h} returns from the six-argument overload before {@code downloads},
     * {@code library} or {@code archives} is ever read, so substituting a test double for either at
     * the delegation site leaves this test green. The production seams are asserted where they can
     * actually be observed — {@link #httpArchives_buildsAnHttpSourceOverTheGivenRepo} pins the
     * factory itself, and no offline test can distinguish which instance the delegation passed.
     * </p>
     */
    @Test
    void run_threeArgOverload_helpPrintsTheUsageBannerAndExitsZero() throws Exception
    {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        int rc = CdiscValidate.run(new String[]
        {
                "-h"
        }, new java.io.PrintStream(out, true, java.nio.charset.StandardCharsets.UTF_8),
                new java.io.PrintStream(err, true, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(0, rc, "--help exits 0");
        assertTrue(
                out.toString(java.nio.charset.StandardCharsets.UTF_8)
                        .contains("Usage: CdiscValidate [options]"),
                "the usage banner is written to the out stream");
    }

    // ------------------------------------------------------------------
    // FL-a: first-character CSV quoting, the runtime-report stem, the -dv / --define-family
    // normalisation, the store publication and seed-target precedence, the writer properties and
    // the parse-time switches
    // ------------------------------------------------------------------


    /** A quote-forcing character forces quoting at index 0 too, not only inside the value. */
    @Test
    void appendCsv_aQuoteForcingCharacterInFirstPosition_isQuoted() throws Exception
    {
        for (String value : List.of(",a", "\"a", "\na", "\ra"))
        {
            StringBuilder sb = new StringBuilder();
            appendCsv(sb, value);
            assertEquals("\"" + value.replace("\"", "\"\"") + "\"", sb.toString(),
                    "a leading special character must still force quoting: " + value);
        }
    }


    /**
     * The runtime CSV is named after the shared output stem, whole: the stem has already lost its
     * report extension, so no dot in it is an extension separator — neither one that opens the name
     * (a hidden file) nor one inside it (F62).
     */
    @Test
    void resolveRuntimeReportPath_appendsToTheWholeSharedStem() throws Exception
    {
        CdiscValidate.Args a = new CdiscValidate.Args();
        Path dir = Path.of("out").toAbsolutePath();
        assertEquals(dir.resolve(".report.runtime.csv"),
                resolveRuntimeReportPath(a, dir.resolve(".report")));
        assertEquals(dir.resolve("study.runtime.csv"),
                resolveRuntimeReportPath(a, dir.resolve("study")));
        assertEquals(dir.resolve("study.final.runtime.csv"),
                resolveRuntimeReportPath(a, dir.resolve("study.final")));
    }

    /** A lister that fails the way a directory without read permission does. */
    private static final CdiscValidate.DirectoryLister UNLISTABLE = aDir ->
    {
        throw new java.nio.file.AccessDeniedException(aDir.toString(), null, "fake: no read");
    };

    /**
     * F68 (Wf-P4): a {@code -d} directory that exists but cannot be listed ends the remote
     * {@code -rd} plan with one error line naming it, before anything is uploaded.
     */
    @Test
    void planReferenceData_anUnlistableDataDirectoryIsAnError(
            @org.junit.jupiter.api.io.TempDir Path aDir)
        throws Exception
    {
        Path data = Files.createDirectory(aDir.resolve("study"));
        Path reference = Files.createDirectory(aDir.resolve("reference"));
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.data = data.toString();
        a.referenceData.add(reference.toString());
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();

        Object plan = planReferenceData(a, err, UNLISTABLE);

        assertNull(plan, "no plan from a -d directory that cannot be listed");
        assertEquals(
                "Error: cannot list --data directory " + data + ": " + data + ": fake: no read"
                        + System.lineSeparator(),
                err.toString(java.nio.charset.StandardCharsets.UTF_8));
    }


    /**
     * F68 (Wf-P4): a {@code -rd} directory that exists but cannot be listed ends the plan with one
     * error line naming it. The {@code -d} here is a single file, which needs no listing.
     */
    @Test
    void planReferenceData_anUnlistableReferenceDirectoryIsAnError(
            @org.junit.jupiter.api.io.TempDir Path aDir)
        throws Exception
    {
        Path data = Files.writeString(aDir.resolve("dm.csv"), "USUBJID\n1\n");
        Path reference = Files.createDirectory(aDir.resolve("reference"));
        CdiscValidate.Args a = new CdiscValidate.Args();
        a.data = data.toString();
        a.referenceData.add(reference.toString());
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();

        Object plan = planReferenceData(a, err, UNLISTABLE);

        assertNull(plan, "no plan from a -rd directory that cannot be listed");
        assertEquals(
                "Error: cannot list reference data directory " + reference + ": " + reference
                        + ": fake: no read" + System.lineSeparator(),
                err.toString(java.nio.charset.StandardCharsets.UTF_8));
    }


    /**
     * {@code -dv}: both spellings of 2.0 and 2.1 are accepted and normalised, absent stays absent,
     * and anything else is a usage error rather than a silent fallback to auto-detection.
     */
    @Test
    void normalizeDefineVersion_acceptsTheTwoVersionsInEitherSpellingAndNothingElse()
        throws Exception
    {
        assertEquals("2.0", normalizeDefineVersion("2.0"));
        assertEquals("2.1", normalizeDefineVersion("2.1"));
        assertEquals("2.1", normalizeDefineVersion(" 2-1 "));
        assertNull(normalizeDefineVersion(null), "absent stays absent");
        assertNull(normalizeDefineVersion("  "), "a blank value is absent, not a version");
        java.lang.reflect.InvocationTargetException e = assertThrows(
                java.lang.reflect.InvocationTargetException.class,
                () -> normalizeDefineVersion("3.0"));
        assertTrue(e.getCause() instanceof CdiscValidate.UsageException, e.getCause().toString());
        assertTrue(e.getCause().getMessage().contains("got \"3.0\""), e.getCause().getMessage());
    }


    /** {@code --define-family} values are trimmed, blanks dropped, and repeats folded by case. */
    @Test
    void parseDefineFamilies_dropsBlanksAndKeepsTheFirstSpellingOfACaseInsensitiveRepeat()
        throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("parseDefineFamilies", List.class);
        m.setAccessible(true);
        assertEquals(List.of("CDISC", "PMDA"),
                m.invoke(null, List.of(" CDISC", "cdisc", "", " ", "PMDA ", "Pmda")));
    }


    /** The remedy names the right repair for a store written by a newer and by an older build. */
    @Test
    void storeRemedy_namesAnUpgradeForANewerStoreAndAReSeedForAnOlderOne()
    {
        assertEquals(" Upgrade this tool, or replace the store with --seed-cache --seed-overwrite.",
                CdiscValidate.storeRemedy(new net.cumba.cdisc.metadata.store.StoreFormatException(
                        Path.of("new.zip"), 9, 5)));
        assertTrue(
                CdiscValidate
                        .storeRemedy(new net.cumba.cdisc.metadata.store.StoreFormatException(
                                Path.of("old.zip"), 3, 5))
                        .startsWith(" Re-seed it with --seed-cache"));
    }


    /**
     * {@code -mr} reaches exactly the writer that declares {@code maxRowsPerSheet} (XLSX), as the
     * declared property; without {@code -mr}, and for a writer declaring no such property, nothing.
     */
    @Test
    void writerProperties_carryTheRowCapOnlyToAWriterThatDeclaresIt() throws Exception
    {
        net.cumba.corej.core.report.ReportFormat xlsx = net.cumba.corej.core.report.ServiceReportManager
                .getInstance().findReportFormat("xlsx");
        net.cumba.corej.core.report.ReportFormat json = net.cumba.corej.core.report.ServiceReportManager
                .getInstance().findReportFormat("json");
        assertNotNull(xlsx, "the XLSX writer is on the test classpath");
        assertNotNull(json, "the JSON writer is on the test classpath");

        CdiscValidate.Args a = new CdiscValidate.Args();
        assertEquals(Map.of(), writerProperties(xlsx, a), "no -mr, no writer property");

        a.maxReportRows = 5;
        Map<net.cumba.datatable.io.Property, String> properties = writerProperties(xlsx, a);
        assertEquals(1, properties.size(), properties.toString());
        Map.Entry<net.cumba.datatable.io.Property, String> only = properties.entrySet().iterator()
                .next();
        assertEquals("maxRowsPerSheet", only.getKey().name());
        assertEquals("5", only.getValue());
        assertEquals(Map.of(), writerProperties(json, a),
                "a writer that declares no row cap gets no property");
    }


    /** {@code -sl} reaches the run's params; without it the params carry no threshold. */
    @Test
    void toParams_carriesTheSeverityThresholdOnlyWhenGiven() throws Exception
    {
        assertEquals(net.cumba.datatable.report.Severity.ERROR,
                toParams(parse("-d", "/tmp", "-sl", "Error")).severityThreshold());
        assertNull(toParams(parse("-d", "/tmp")).severityThreshold());
    }


    /** Every installer input lands under its own type, in the fixed install order. */
    @Test
    void installerInputs_mapsEveryOptionToItsTypeInInstallOrder()
    {
        CdiscValidate.Args a = parse("--install-dictionaries", "--meddra", "m", "--whodrug", "w",
                "--loinc", "l", "--medrt", "r", "--unii", "u", "--snomed", "s", "--neoplasm", "n",
                "--hgnc", "h");
        assertEquals(
                List.of("meddra=m", "whodrug=w", "loinc=l", "medrt=r", "unii=u", "snomed=s",
                        "neoplasm=n", "hgnc=h"),
                a.installerInputs().entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                        .toList());
    }


    /** Every falsey {@code -vx} token switches the conformance run off. */
    @Test
    void validateXml_aFalseyValueDisablesIt()
    {
        for (String falsey : List.of("n", "no", "false", "0", "f", " N "))
        {
            assertFalse(parse("-d", "/tmp", "-dxp", "define.xml", "-vx", falsey).validateXml,
                    "-vx " + falsey + " must disable the conformance run");
        }
        assertTrue(parse("-d", "/tmp", "-dxp", "define.xml", "-vx", "y", "--define-family",
                "CDISC").validateXml);
    }


    /** A picocli conversion error keeps picocli's own message, which names option and value. */
    @Test
    void argsParse_aConversionErrorKeepsTheMessageNamingTheOption()
    {
        CdiscValidate.UsageException e = assertThrows(CdiscValidate.UsageException.class,
                () -> parse("-d", "/tmp", "-mr", "lots"));
        assertTrue(e.getMessage().contains("--max-report-rows") && e.getMessage().contains("lots"),
                e.getMessage());
    }


    /**
     * The version-select options are noted as ignored in a maintenance mode (seeding here) and are
     * NOT noted in a validate run, where they select the dictionary version.
     */
    @Test
    void versionSelectOptions_areNotedIgnoredWhenSeeding_butNotInAValidateRun()
    {
        java.io.ByteArrayOutputStream seedErr = new java.io.ByteArrayOutputStream();
        CdiscValidate.Args.parse(new String[]
        {
                "--seed-cache-from-dir", "pkl", "--meddra-version", "27.0"
        }, new java.io.PrintStream(seedErr, true, java.nio.charset.StandardCharsets.UTF_8));
        String seeding = seedErr.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(seeding.contains("Note: ignoring unsupported options: --meddra-version"),
                seeding);

        java.io.ByteArrayOutputStream runErr = new java.io.ByteArrayOutputStream();
        CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "--meddra-version", "27.0"
        }, new java.io.PrintStream(runErr, true, java.nio.charset.StandardCharsets.UTF_8));
        String validating = runErr.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(validating.contains("ignoring unsupported options"), validating);
    }


    /**
     * An explicit {@code -ca} is published as an absolute path and the restore action clears it
     * again; a blank {@code -ca} is no store, so with nothing configured and no app-default store
     * nothing is published.
     */
    @Test
    void applyMetadataStoreConfiguration_publishesAnExplicitStoreAndRestores(
            @org.junit.jupiter.api.io.TempDir Path dir)
        throws Exception
    {
        String savedStore = System.getProperty(STORE_PROPERTY);
        String savedDefault = System.getProperty(STORE_DEFAULT_PROPERTY);
        try
        {
            System.setProperty(STORE_DEFAULT_PROPERTY, dir.resolve("absent.zip").toString());
            System.clearProperty(STORE_PROPERTY);

            Runnable restore = applyMetadataStoreConfiguration("named.zip");
            assertEquals(Path.of("named.zip").toAbsolutePath().toString(),
                    System.getProperty(STORE_PROPERTY));
            restore.run();
            assertNull(System.getProperty(STORE_PROPERTY), "the restore clears what it set");

            Runnable none = applyMetadataStoreConfiguration("  ");
            assertNull(System.getProperty(STORE_PROPERTY), "a blank -ca names no store");
            none.run();
            assertNull(System.getProperty(STORE_PROPERTY));
        }
        finally
        {
            restoreProperty(STORE_DEFAULT_PROPERTY, savedDefault);
            restoreProperty(STORE_PROPERTY, savedStore);
        }
    }


    /**
     * Without {@code -ca}, the app-default store (the store's default tier) is published only when
     * it exists AND nothing is configured — a configured store is never overridden, and with no
     * default tier there is nothing to publish.
     */
    @Test
    void applyMetadataStoreConfiguration_publishesTheAppDefaultOnlyWhenItExistsAndNothingIsConfigured(
            @org.junit.jupiter.api.io.TempDir Path dir)
        throws Exception
    {
        // An ambient CDISC_METADATA_STORE is a configured store, which outranks the tiers this
        // case pins, and a JVM cannot clear its own environment.
        assertNull(System.getenv(STORE_ENV), "unset " + STORE_ENV + " before running these tests");
        String savedStore = System.getProperty(STORE_PROPERTY);
        String savedDefault = System.getProperty(STORE_DEFAULT_PROPERTY);
        try
        {
            Path appDefault = dir.resolve("app").resolve("metadata-cache.zip");
            System.clearProperty(STORE_PROPERTY);
            System.clearProperty(STORE_DEFAULT_PROPERTY);

            Runnable unmapped = applyMetadataStoreConfiguration(null);
            assertNull(System.getProperty(STORE_PROPERTY), "no default tier, nothing to publish");
            unmapped.run();

            System.setProperty(STORE_DEFAULT_PROPERTY, appDefault.toString());
            Runnable absent = applyMetadataStoreConfiguration(null);
            assertNull(System.getProperty(STORE_PROPERTY),
                    "no app-default store, nothing to publish");
            absent.run();

            Files.createDirectories(appDefault.getParent());
            Files.write(appDefault, new byte[]
            {
                    0
            });
            Runnable published = applyMetadataStoreConfiguration(null);
            assertEquals(appDefault.toString(), System.getProperty(STORE_PROPERTY));
            published.run();
            assertNull(System.getProperty(STORE_PROPERTY));

            System.setProperty(STORE_PROPERTY, "configured.zip");
            Runnable untouched = applyMetadataStoreConfiguration(null);
            assertEquals("configured.zip", System.getProperty(STORE_PROPERTY),
                    "a configured store is never overridden by the app default");
            untouched.run();
            assertEquals("configured.zip", System.getProperty(STORE_PROPERTY));
        }
        finally
        {
            restoreProperty(STORE_DEFAULT_PROPERTY, savedDefault);
            restoreProperty(STORE_PROPERTY, savedStore);
        }
    }


    /**
     * The seed target: {@code -ca} wins, then the configured store, then the app default (the
     * default tier) — which, being a target to create, is used whether or not it exists; with none
     * of them the seed is a usage error naming all three.
     */
    @Test
    void resolveSeedTargetStore_caThenTheConfiguredStoreThenTheAppDefault(
            @org.junit.jupiter.api.io.TempDir Path dir)
        throws Exception
    {
        // An ambient CDISC_METADATA_STORE is a configured store, which outranks the tiers this
        // case pins, and a JVM cannot clear its own environment.
        assertNull(System.getenv(STORE_ENV), "unset " + STORE_ENV + " before running these tests");
        String savedStore = System.getProperty(STORE_PROPERTY);
        String savedDefault = System.getProperty(STORE_DEFAULT_PROPERTY);
        try
        {
            Path appDefault = dir.resolve("app").resolve("metadata-cache.zip");
            System.setProperty(STORE_DEFAULT_PROPERTY, appDefault.toString());
            System.clearProperty(STORE_PROPERTY);
            CdiscValidate.Args a = new CdiscValidate.Args();

            a.cache = "named.zip";
            assertEquals(Path.of("named.zip").toAbsolutePath(), resolveSeedTargetStore(a));
            System.setProperty(STORE_PROPERTY, "configured.zip");
            assertEquals(Path.of("named.zip").toAbsolutePath(), resolveSeedTargetStore(a),
                    "-ca outranks a configured store");

            a.cache = " ";
            assertEquals(Path.of("configured.zip").toAbsolutePath(), resolveSeedTargetStore(a),
                    "a blank -ca names no store");
            a.cache = null;
            assertEquals(Path.of("configured.zip").toAbsolutePath(), resolveSeedTargetStore(a));

            System.clearProperty(STORE_PROPERTY);
            assertEquals(appDefault.toAbsolutePath(), resolveSeedTargetStore(a));

            System.clearProperty(STORE_DEFAULT_PROPERTY);
            java.lang.reflect.InvocationTargetException none = assertThrows(
                    java.lang.reflect.InvocationTargetException.class,
                    () -> resolveSeedTargetStore(a));
            assertTrue(none.getCause() instanceof CdiscValidate.UsageException, none::toString);
            assertEquals(
                    "No metadata store to seed: pass -ca, or set CDISC_METADATA_STORE, "
                            + "cdisc.metadata.store or cdisc.metadata.store.default.",
                    none.getCause().getMessage());
        }
        finally
        {
            restoreProperty(STORE_DEFAULT_PROPERTY, savedDefault);
            restoreProperty(STORE_PROPERTY, savedStore);
        }
    }


    /**
     * The CLI's row of the PLAN-feature-profile-directory path matrix (PD-Q4: today's path): the
     * default tier is mapped onto {@code <home>/.cumbaDataBrowser/metadata-cache.zip}, never over a
     * value set from outside, and never into the engine's {@code cdisc.metadata.store}; an absent
     * or unusable home falls back to the working directory, as the former library default did.
     */
    @Test
    void publishApplicationDefaults_mapsTheDefaultTierOntoTheHomeStore(
            @org.junit.jupiter.api.io.TempDir Path dir)
    {
        String savedStore = System.getProperty(STORE_PROPERTY);
        String savedDefault = System.getProperty(STORE_DEFAULT_PROPERTY);
        try
        {
            System.clearProperty(STORE_PROPERTY);
            System.clearProperty(STORE_DEFAULT_PROPERTY);

            CdiscValidate.publishApplicationDefaults(dir.toString());
            assertEquals(dir.resolve(".cumbaDataBrowser").resolve("metadata-cache.zip").toString(),
                    System.getProperty(STORE_DEFAULT_PROPERTY));
            assertNull(System.getProperty(STORE_PROPERTY),
                    "only the default tier: the engine's store property stays unset");

            System.setProperty(STORE_DEFAULT_PROPERTY, "/srv/store.zip");
            CdiscValidate.publishApplicationDefaults(dir.toString());
            assertEquals("/srv/store.zip", System.getProperty(STORE_DEFAULT_PROPERTY),
                    "a value set from outside is kept");

            System.setProperty(STORE_DEFAULT_PROPERTY, " ");
            CdiscValidate.publishApplicationDefaults(null);
            assertEquals(
                    Path.of(".").resolve(".cumbaDataBrowser").resolve("metadata-cache.zip")
                            .toString(),
                    System.getProperty(STORE_DEFAULT_PROPERTY),
                    "a blank value counts as unset; no home: the working directory");

            assertEquals(Path.of(".").resolve(".cumbaDataBrowser"),
                    CdiscValidate.applicationDirectory("bad\0home"));
        }
        finally
        {
            restoreProperty(STORE_DEFAULT_PROPERTY, savedDefault);
            restoreProperty(STORE_PROPERTY, savedStore);
        }
    }

    private static final String STORE_ENV = net.cumba.datatable.metadatacache.MetadataCacheLocator.ENV_METADATA_STORE;

    private static final String STORE_PROPERTY = net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY;

    private static final String STORE_DEFAULT_PROPERTY = net.cumba.datatable.metadatacache.MetadataCacheLocator.SP_METADATA_STORE_DEFAULT;

    private static void restoreProperty(String aKey, String aSaved)
    {
        if (aSaved == null)
        {
            System.clearProperty(aKey);
        }
        else
        {
            System.setProperty(aKey, aSaved);
        }
    }


    private static CdiscValidate.Args parse(String... aArgs)
    {
        return CdiscValidate.Args.parse(aArgs,
                new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true,
                        java.nio.charset.StandardCharsets.UTF_8));
    }


    private static Object planReferenceData(CdiscValidate.Args a,
            java.io.ByteArrayOutputStream aErr, CdiscValidate.DirectoryLister aLister)
        throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("planReferenceData",
                CdiscValidate.Args.class, java.io.PrintStream.class,
                CdiscValidate.DirectoryLister.class);
        m.setAccessible(true);
        try (java.io.PrintStream err = new java.io.PrintStream(aErr, true,
                java.nio.charset.StandardCharsets.UTF_8))
        {
            return m.invoke(null, a, err, aLister);
        }
    }


    private static Path resolveRuntimeReportPath(CdiscValidate.Args a, Path outputBase)
        throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("resolveRuntimeReportPath",
                CdiscValidate.Args.class, Path.class);
        m.setAccessible(true);
        return (Path) m.invoke(null, a, outputBase);
    }


    private static String normalizeDefineVersion(String raw) throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("normalizeDefineVersion", String.class);
        m.setAccessible(true);
        return (String) m.invoke(null, raw);
    }


    private static Map<net.cumba.datatable.io.Property, String> writerProperties(
            net.cumba.corej.core.report.ReportFormat aFormat, CdiscValidate.Args a)
        throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("writerProperties",
                net.cumba.corej.core.report.ReportFormat.class, CdiscValidate.Args.class);
        m.setAccessible(true);
        return (Map<net.cumba.datatable.io.Property, String>) m.invoke(null, aFormat, a);
    }


    private static Runnable applyMetadataStoreConfiguration(String aExplicitStore) throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("applyMetadataStoreConfiguration",
                String.class);
        m.setAccessible(true);
        return (Runnable) m.invoke(null, aExplicitStore);
    }


    private static Path resolveSeedTargetStore(CdiscValidate.Args a) throws Exception
    {
        Method m = CdiscValidate.class.getDeclaredMethod("resolveSeedTargetStore",
                CdiscValidate.Args.class);
        m.setAccessible(true);
        return (Path) m.invoke(null, a);
    }
}
