package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import net.cumba.datatable.dictionary.convert.DictionaryDirectoryResolver;
import net.cumba.datatable.dictionary.convert.DictionaryInstaller;
import net.cumba.datatable.dictionary.house.DictionaryStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-dictionary-seeder} Phase 6b — the CLI's dictionary surface, driven end to end through
 * {@code CdiscValidate.run(String[], PrintStream, PrintStream)} like
 * {@link CdiscValidateSeedCacheTest}: the {@code --install-dictionaries} maintenance mode, the
 * promoted-but-inert installer inputs, the per-run {@code --dictionaries-dir} params carry, the
 * version-select options, and the stderr {@code Dictionary basis} line (D13 surface 5).
 *
 * <p>
 * Install-mode cases use a synthetic UNII raw distribution (the smallest vendor layout) and no
 * network. The two end-of-run basis-line cases run a real validation and therefore need CDISC
 * Library metadata; like the other end-to-end CLI tests they tolerate an unreachable Library by
 * skipping their assertions rather than failing on infrastructure.
 * </p>
 */
@org.junit.jupiter.api.extension.ExtendWith(WorkingDirectoryStaysCleanExtension.class)
@org.junit.jupiter.api.extension.ExtendWith(HomeStaysCleanExtension.class)
class CdiscValidateInstallDictionariesTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    /**
     * States the ambient configuration these tests depend on instead of inheriting it silently: the
     * degraded-run case asserts that NO dictionary loads, which holds only while nothing in the
     * environment quietly supplies one.
     *
     * <p>
     * ⚠ The third assertion this method used to carry — {@code assertFalse(Files.isDirectory("./
     * dictionaries"))} — was <b>removed</b>, not relaxed. It was self-disarming: a mutant that
     * redirected an install into the module directory left the directory behind, and from then on
     * every pitest minion for this class failed here, in {@code @BeforeAll}, before running a
     * single test. JUnit reported a container error and pitest scored the mutant {@code RUN_ERROR}
     * with {@code detected='true'} and {@code numberOfTestsRun='0'} — 37 mutants counted as killed
     * without a test having observed any of them. {@link WorkingDirectoryStaysCleanExtension} now
     * both asserts the redirect (a real kill, by a test that ran) and removes the residue, so the
     * precondition holds by construction instead of by an assertion that stops the class.
     * </p>
     *
     * <p>
     * The env var and system property stay here: nothing in this suite can create them, so neither
     * check can disarm itself, and a container-level failure is the honest report for a machine
     * configured in a way these tests cannot run under.
     * </p>
     */
    @BeforeAll
    static void noAmbientDictionaryStoreMayBeConfigured()
    {
        assertNull(System.getenv(DictionaryDirectoryResolver.ENV_DIR),
                "unset " + DictionaryDirectoryResolver.ENV_DIR + " before running these tests");
        assertNull(System.getProperty(DictionaryDirectoryResolver.SP_DIR),
                "clear -D" + DictionaryDirectoryResolver.SP_DIR + " before running these tests");
    }


    /**
     * One case ({@code installFallsBackToTheSystemPropertyTarget}) sets the
     * {@code corej.dictionariesDir} system property deliberately; clear it so no case inherits
     * another's store. The download-URL overrides are cleared for the same reason — and so that no
     * later case could ever fall back to the real authorities.
     */
    @AfterEach
    void clearTheDictionaryProperties()
    {
        System.clearProperty(DictionaryDirectoryResolver.SP_DIR);
        System.clearProperty("corej.dictionaries.evsBaseUrl");
        System.clearProperty("corej.dictionaries.uniiArchiveUrl");
        System.clearProperty("corej.dictionaries.hgncUrl");
    }

    /**
     * Four rows of genenames.org's HGNC complete set (CC0, downloaded 2026-11-03 — the
     * {@code cumba-datatable-dictionary} test excerpt's rows, cut to the four columns the converter
     * reads): three approved symbols, the newest {@code date_modified} 2026-10-23 being the
     * version, and one withdrawn entry that must not install.
     */
    private static final byte[] HGNC_EXCERPT = String.join("\n",
            "hgnc_id\tsymbol\tstatus\tdate_modified", "HGNC:5\tA1BG\tApproved\t2023-01-20",
            "HGNC:27622\tFRRS1\tApproved\t2026-10-23", "HGNC:3430\tERBB2\tApproved\t2023-01-20",
            "HGNC:1\tA12M1\tEntry Withdrawn\t", "").getBytes(StandardCharsets.UTF_8);

    /**
     * A loopback stand-in for the four credential-free authorities, wired in through the
     * URL-override system properties for the lifetime of one test: NCI EVS serving MED-RT (flat
     * file + DTS zip) and the SEND CT pair (space-named files), and precisionFDA serving the UNII
     * zip behind its 308 redirect, and genenames.org serving the HGNC complete set. Unmatched paths
     * get the EVS SPA shell — HTTP 200, {@code text/html} — exactly like the real host.
     */
    private static final class StubAuthorities implements AutoCloseable
    {

        private static final byte[] SPA_SHELL = ("<!doctype html><html><head><title>NCI EVS"
                + "</title></head><body><div id=\"root\"></div></body></html>")
                        .getBytes(StandardCharsets.UTF_8);

        private final com.sun.net.httpserver.HttpServer server;

        private final Map<String, byte[]> files = new java.util.LinkedHashMap<>();

        StubAuthorities() throws IOException
        {
            files.put("/ftp1/MED-RT/MEDRT.txt",
                    "Cyclooxygenase Inhibitors [MoA]\tN0000000160\tMED-RT\n"
                            .getBytes(StandardCharsets.UTF_8));
            files.put("/ftp1/MED-RT/Core_MEDRT_DTS.zip",
                    zip("MEDRT_Release_Notes_20260706.txt", "2026.07.06\n"));
            files.put("/ftp1/CDISC/SEND/SEND Terminology.txt", String.join("\n",
                    "Code\tCodelist Code\tExtensible\tCodelist Name\tCDISC Submission Value",
                    "C3677\tC88025\tNo\tNeoplasm Type\tADENOMA, BENIGN",
                    "C3678\tC88025\tNo\tNeoplasm Type\tADENOMA, MALIGNANT", "")
                    .getBytes(StandardCharsets.UTF_8));
            files.put("/ftp1/CDISC/SEND/SEND Publication Date Stamp.txt",
                    "2026-03-27\n".getBytes(StandardCharsets.UTF_8));
            files.put("/gateway/UNII_Data.zip", zip("UNII_Records_4Aug2026.txt",
                    "UNII\tDISPLAY_NAME\nR16CO5Y76E\tASPIRIN\nH4L5F6D7S8\tSODIUM CHLORIDE\n"));
            files.put("/hgnc/tsv/hgnc_complete_set.txt", HGNC_EXCERPT);

            server = com.sun.net.httpserver.HttpServer.create(
                    new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0),
                    0);
            server.createContext("/", this::dispatch);
            server.createContext("/uniisearch/", this::redirect);
            server.start();
            String base = "http://" + java.net.InetAddress.getLoopbackAddress().getHostAddress()
                    + ":" + server.getAddress().getPort();
            System.setProperty("corej.dictionaries.evsBaseUrl", base + "/ftp1/");
            System.setProperty("corej.dictionaries.uniiArchiveUrl",
                    base + "/uniisearch/archive/latest/UNII_Data.zip");
            System.setProperty("corej.dictionaries.hgncUrl",
                    base + "/hgnc/tsv/hgnc_complete_set.txt");
        }


        private void dispatch(com.sun.net.httpserver.HttpExchange aExchange) throws IOException
        {
            byte[] body = files.get(aExchange.getRequestURI().getPath());
            aExchange.getResponseHeaders().set("Content-Type",
                    body == null ? "text/html" : "application/octet-stream");
            byte[] payload = body == null ? SPA_SHELL : body;
            aExchange.sendResponseHeaders(200, payload.length);
            try (java.io.OutputStream out = aExchange.getResponseBody())
            {
                out.write(payload);
            }
        }


        private void redirect(com.sun.net.httpserver.HttpExchange aExchange) throws IOException
        {
            aExchange.getResponseHeaders().set("Location",
                    "http://" + java.net.InetAddress.getLoopbackAddress().getHostAddress() + ":"
                            + server.getAddress().getPort() + "/gateway/UNII_Data.zip");
            aExchange.sendResponseHeaders(308, -1);
            aExchange.close();
        }


        private static byte[] zip(String aEntryName, String aContent) throws IOException
        {
            var bytes = new ByteArrayOutputStream();
            try (var out = new java.util.zip.ZipOutputStream(bytes))
            {
                out.putNextEntry(new java.util.zip.ZipEntry(aEntryName));
                out.write(aContent.getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
            return bytes.toByteArray();
        }


        @Override
        public void close()
        {
            server.stop(0);
            System.clearProperty("corej.dictionaries.evsBaseUrl");
            System.clearProperty("corej.dictionaries.uniiArchiveUrl");
            System.clearProperty("corej.dictionaries.hgncUrl");
        }
    }


    private record Run(int exitCode, String out, String err)
    {
    }

    private static Run invoke(String... aArgs) throws Exception
    {
        return invoke(OfflineCli.DENIED, aArgs);
    }


    /**
     * The download-path variant: runs with the <b>production</b> download seam, which resolves the
     * two authority URLs from the system properties {@link StubAuthorities} overrides — so these
     * cases still exercise the real {@code HttpDictionarySource}, against loopback. Everything else
     * in this class installs from a local path and must never be able to reach a network at all.
     */
    private static Run invokeDownloading(String... aArgs) throws Exception
    {
        return invoke(CdiscValidate.httpDownloads(), aArgs);
    }


    private static Run invoke(CdiscValidate.DictionaryDownloads aDownloads, String... aArgs)
        throws Exception
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code;
        try (PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
                PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8))
        {
            code = CdiscValidate.run(aArgs, o, e, aDownloads, OfflineCli.NO_ARCHIVE,
                    net.cumba.cdisc.metadata.store.seed.StoreCodetablesUpdate::update);
        }
        return new Run(code, out.toString(StandardCharsets.UTF_8),
                err.toString(StandardCharsets.UTF_8));
    }


    /** A minimal-but-valid UNII raw distribution; the version rides in the file name. */
    private Path uniiRawDir(String version) throws IOException
    {
        Path raw = Files.createDirectories(tempDir.resolve("raw-" + version));
        Files.writeString(raw.resolve("UNII_Records_" + version + ".txt"),
                String.join("\n", "UNII\tDISPLAY_NAME\tMF\tINCHIKEY",
                        "R16CO5Y76E\tASPIRIN\tC9H8O4\tBSYNRYMUTXBXSQ",
                        "H4L5F6D7S8\tSODIUM CHLORIDE\tClNa\t", "") + "\n",
                StandardCharsets.UTF_8);
        return raw;
    }


    private Path store()
    {
        return tempDir.resolve("store");
    }


    private Map<String, String> manifest() throws IOException
    {
        return MAPPER.readValue(Files.readAllBytes(store().resolve(DictionaryStore.MANIFEST)),
                MAPPER.getTypeFactory().constructMapType(java.util.LinkedHashMap.class,
                        String.class, String.class));
    }

    // ------------------------------------------------------------------
    // --install-dictionaries (standalone maintenance mode)
    // ------------------------------------------------------------------


    /**
     * The happy path: no validation inputs, the target store is CREATED (install mode is exempt
     * from the resolver's hard-error-on-missing rule), the document lands under
     * {@code <store>/<type>/<version>/}, and the selection manifest binds the version.
     */
    @Test
    void installsAUniiDistributionIntoAVersionedStore() throws Exception
    {
        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--unii", uniiRawDir("4Aug2026").toString());

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(
                Files.isRegularFile(
                        store().resolve("unii").resolve("4Aug2026").resolve("unii.json")),
                "the converted document must land in the versioned layout");
        assertEquals("4Aug2026", manifest().get("unii"), "the first install binds the selection");
        assertTrue(run.err().contains("1 installed"), run.err());
    }


    /**
     * F-cli-01, the mutant this class exists to kill: negating the {@code --dictionaries-dir} guard
     * at the head of {@code installTargetDir}'s D4 precedence chain drops the explicit flag and the
     * install lands in the CWD-relative {@code ./dictionaries} default instead. The redirect is
     * asserted on three independent surfaces — the summary line names the requested store, the
     * store holds the document, and the default directory was not created — so it is KILLED by a
     * test that ran and observed it rather than scored {@code RUN_ERROR} because it poisoned the
     * next minion. {@link WorkingDirectoryStaysCleanExtension} removes the residue.
     */
    @Test
    void installGoesWhereTheFlagSaysAndNowhereElse() throws Exception
    {
        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--unii", uniiRawDir("4Aug2026").toString());

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(run.err().contains("Dictionaries installed into " + store() + ":"),
                "the summary must name the store the caller chose: " + run.err());
        assertTrue(Files.isDirectory(store().resolve("unii")), run.err());
        assertFalse(Files.exists(Path.of(DictionaryDirectoryResolver.DEFAULT_DIR)),
                "--dictionaries-dir was given, so the CWD-relative ./dictionaries default must "
                        + "never be created — a single flipped guard is all it takes");
    }


    /** What the CLI installs is exactly what a validate run's store then binds. */
    @Test
    void whatTheCliInstallsIsWhatTheStoreLoads() throws Exception
    {
        invoke("--install-dictionaries", "--dictionaries-dir", store().toString(), "--unii",
                uniiRawDir("4Aug2026").toString());

        assertEquals("4Aug2026", DictionaryStore.load(store(), Map.of()).versionOf("unii"));
    }


    /** {@code --dry-run} converts and validates but writes nothing — not even the store root. */
    @Test
    void dryRunWritesNothingNotEvenTheStoreDirectory() throws Exception
    {
        Run run = invoke("--install-dictionaries", "--dry-run", "--dictionaries-dir",
                store().toString(), "--unii", uniiRawDir("4Aug2026").toString());

        assertEquals(0, run.exitCode(), run.err());
        assertFalse(Files.exists(store()), "a dry run must write nothing at all");
        assertTrue(run.err().contains("dry run"), run.err());
        assertTrue(run.err().contains("1 installed"),
                "the report still says what a real run would do: " + run.err());
    }


    /**
     * Phase 7a's single-command route: an install run naming no input downloads and installs the
     * four credential-free dictionaries — MED-RT, UNII, neoplasm, HGNC — licences and provenance
     * included. The authorities are a loopback stub (via the URL-override system properties);
     * nothing here touches the public internet.
     */
    @Test
    void noInputInstallsTheFourCredentialFreeDictionariesByDownload() throws Exception
    {
        try (StubAuthorities _ = new StubAuthorities())
        {
            Run run = invokeDownloading("--install-dictionaries", "--dictionaries-dir",
                    store().toString());

            assertEquals(0, run.exitCode(), run.err());
            assertTrue(run.err().contains("4 installed"), run.err());
            assertTrue(
                    Files.isRegularFile(
                            store().resolve("hgnc").resolve("2026-10-23").resolve("hgnc.json")),
                    "HGNC installs under its newest date_modified: " + run.err());
            assertTrue(Files.isRegularFile(
                    store().resolve("medrt").resolve("2026.07.06").resolve("medrt.json")));
            assertTrue(Files.isRegularFile(
                    store().resolve("unii").resolve("4Aug2026").resolve("unii.json")));
            assertTrue(
                    Files.isRegularFile(store().resolve("neoplasm").resolve("2026-03-27")
                            .resolve("neoplasm.json")),
                    "neoplasm must install with a real version from the fetched date stamp");
            assertTrue(
                    Files.isRegularFile(store().resolve("medrt").resolve("2026.07.06")
                            .resolve("LICENSES").resolve("MEDRT.txt")),
                    "each type's licence notice is written beside its data");
            String sources = Files.readString(store().resolve("SOURCES.md"));
            assertTrue(sources.contains("## medrt"), sources);
            assertTrue(sources.contains("## unii"), sources);
            assertTrue(sources.contains("## neoplasm"), sources);
            assertTrue(sources.contains("## hgnc"), sources);
            assertTrue(sources.contains("SHA-256 "), sources);
            assertTrue(run.err().contains("terms: "),
                    "the terms location must be surfaced at install time: " + run.err());
        }
    }


    /**
     * G-355: a local {@code --hgnc
     *
    <dir>
     * } holding genenames.org's complete set installs the approved symbols only, versioned by the
     * newest {@code date_modified}, with the CC0 notice beside the data — and a withdrawn entry's
     * symbol is not a valid value.
     */
    @Test
    void aLocalHgncCompleteSetInstallsItsApprovedSymbols() throws Exception
    {
        Path raw = Files.createDirectories(tempDir.resolve("raw-hgnc"));
        Files.write(raw.resolve("hgnc_complete_set.txt"), HGNC_EXCERPT);

        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--hgnc", raw.toString());

        assertEquals(0, run.exitCode(), run.err());
        Path version = store().resolve("hgnc").resolve("2026-10-23");
        String house = Files.readString(version.resolve("hgnc.json"));
        assertTrue(house.contains("\"ERBB2\""), house);
        assertTrue(house.contains("\"HGNC:3430\""), house);
        assertFalse(house.contains("A12M1"), "a withdrawn symbol must not install: " + house);
        assertTrue(Files.isRegularFile(version.resolve("LICENSES").resolve("HGNC.txt")),
                "the CC0 notice is written beside the data");
    }


    /** A bare downloadable option fetches exactly that type, and no other. */
    @Test
    void aBareDownloadableOptionDownloadsOnlyThatType() throws Exception
    {
        try (StubAuthorities _ = new StubAuthorities())
        {
            Run run = invokeDownloading("--install-dictionaries", "--dictionaries-dir",
                    store().toString(), "--medrt");

            assertEquals(0, run.exitCode(), run.err());
            assertTrue(run.err().contains("1 installed"), run.err());
            assertTrue(Files.isDirectory(store().resolve("medrt")));
            assertFalse(Files.exists(store().resolve("unii")),
                    "a named input must not trigger the other downloads");
            assertFalse(Files.exists(store().resolve("neoplasm")));
        }
    }


    /**
     * A type that cannot be downloaded (LOINC needs a free account), requested with no path, is
     * reported as skipped with the reason — never treated as success-with-silence or an error.
     */
    @Test
    void anAccountGatedTypeRequestedWithNoPathIsReportedSkipped() throws Exception
    {
        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--loinc");

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(run.err().contains("skipped: loinc"), run.err());
        assertTrue(run.err().contains("pass --loinc <dir>"),
                "the message must name the fix: " + run.err());
        assertFalse(Files.exists(store().resolve("loinc")), "nothing may be written for it");
    }


    @Test
    void aMissingRawDirectoryFailsWithExitCodeOne() throws Exception
    {
        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--unii", tempDir.resolve("no-such-raw").toString());

        assertEquals(1, run.exitCode());
        assertTrue(run.err().contains("dictionary install failed"), run.err());
    }


    /**
     * ⛔ Batch B4 — one failed type must not abort the rest or discard the report. D11's best-effort
     * contract: MedDRA's typo'd path fails (recorded, exit 1), but LOINC — later in the fixed
     * install order — still installs, and the summary still prints so the operator is told what DID
     * land.
     */
    @Test
    void oneFailedTypeDoesNotAbortTheRestAndTheSummaryStillPrints() throws Exception
    {
        Path loincRaw = Files.createDirectories(tempDir.resolve("loinc-raw"));
        Files.writeString(loincRaw.resolve("Loinc.csv"),
                "\"LOINC_NUM\",\"LONG_COMMON_NAME\",\"VersionLastChanged\"\n"
                        + "\"1558-6\",\"Fasting glucose [Mass/volume] in Serum or Plasma\","
                        + "\"2.80\"\n",
                StandardCharsets.UTF_8);

        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--meddra", tempDir.resolve("no-such-meddra").toString(), "--loinc",
                loincRaw.toString());

        assertEquals(1, run.exitCode(), "a failure anywhere still fails the run: " + run.err());
        assertTrue(run.err().contains("meddra: dictionary install failed"),
                "the failed type is named: " + run.err());
        assertTrue(
                Files.isRegularFile(store().resolve("loinc").resolve("2.80").resolve("loinc.json")),
                "the type AFTER the failure must still have been attempted and installed");
        assertTrue(run.err().contains("1 installed"),
                "the summary must still print so the partial install is visible: " + run.err());
    }


    /**
     * Batch B11 — {@code --dry-run} universally means "write nothing"; a validate run writes a full
     * report, so the combination is rejected rather than silently ignored.
     */
    @Test
    void dryRunOutsideInstallModeIsAUsageError() throws Exception
    {
        Run run = invoke("--dry-run", "-d", "/tmp");

        assertEquals(2, run.exitCode(), run.err());
        assertTrue(run.err().contains("--dry-run"), run.err());
        assertTrue(run.err().contains("--install-dictionaries"),
                "the message names the mode the flag belongs to: " + run.err());
    }


    /** Batch B11 — the other install-mode modifiers are noted as ignored in a validate run. */
    @Test
    void installModifiersJoinTheIgnoreNoteInAValidateRun() throws Exception
    {
        Run run = invoke("--set-default", "--skip-installed", "-dxp",
                tempDir.resolve("no-define.xml").toString());

        assertEquals(2, run.exitCode(), "the run proceeds to (and fails) input validation");
        assertTrue(run.err().contains("Note: ignoring unsupported options"), run.err());
        assertTrue(run.err().contains("--set-default"), run.err());
        assertTrue(run.err().contains("--skip-installed"), run.err());
    }


    /**
     * Batch B11 — the version-<em>selection</em> options select nothing in install mode; saying so
     * keeps {@code --install-dictionaries --meddra-version 27.0} from reading as having bound a
     * version.
     */
    @Test
    void versionSelectOptionsAreNotedIgnoredInInstallMode() throws Exception
    {
        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--unii", uniiRawDir("4Aug2026").toString(), "--unii-version", "4Aug2026");

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(run.err().contains("Note: ignoring unsupported options"), run.err());
        assertTrue(run.err().contains("--unii-version"), run.err());
    }


    /** Batch B11 — a local maintenance mode must not be silently swallowed by {@code --remote}. */
    @Test
    void installDictionariesIsRejectedInRemoteMode() throws Exception
    {
        Run run = invoke("--remote", "http://localhost:1", "--install-dictionaries",
                "--dictionaries-dir", store().toString(), "--unii",
                uniiRawDir("4Aug2026").toString());

        assertEquals(2, run.exitCode(), run.err());
        assertTrue(run.err().contains("--install-dictionaries"), run.err());
        assertTrue(run.err().contains("--remote"), run.err());
        assertFalse(Files.exists(store()), "nothing may be installed on the rejected path");
    }


    /**
     * Manifest discipline through the CLI: a second release installs but does NOT re-point the
     * selection unless {@code --set-default} says so.
     */
    @Test
    void aSecondInstallKeepsTheSelectionUnlessSetDefault() throws Exception
    {
        invoke("--install-dictionaries", "--dictionaries-dir", store().toString(), "--unii",
                uniiRawDir("4Aug2026").toString());

        Run second = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--unii", uniiRawDir("5Sep2026").toString());
        assertEquals(0, second.exitCode(), second.err());
        assertEquals("4Aug2026", manifest().get("unii"), "the bound version is unchanged");
        assertTrue(second.err().contains("--set-default"),
                "the operator is told how to rebind: " + second.err());

        Run rebind = invoke("--install-dictionaries", "--set-default", "--dictionaries-dir",
                store().toString(), "--unii", uniiRawDir("5Sep2026").toString());
        assertEquals(0, rebind.exitCode(), rebind.err());
        assertEquals("5Sep2026", manifest().get("unii"), "--set-default rebinds deliberately");
    }


    /**
     * Phase 7b / D11 — {@code --skip-installed} is what a container entrypoint passes so its
     * boot-time auto-convert is idempotent: re-running the same install leaves an already-installed
     * type/version byte-for-byte alone and says so, instead of re-converting and rewriting it on
     * every start.
     */
    @Test
    void skipInstalledMakesAReinstallANoOp() throws Exception
    {
        invoke("--install-dictionaries", "--dictionaries-dir", store().toString(), "--unii",
                uniiRawDir("4Aug2026").toString());
        Path written = store().resolve("unii").resolve("4Aug2026").resolve("unii.json");
        java.nio.file.attribute.FileTime before = Files.getLastModifiedTime(written);

        Run again = invoke("--install-dictionaries", "--skip-installed", "--dictionaries-dir",
                store().toString(), "--unii", uniiRawDir("4Aug2026").toString());

        assertEquals(0, again.exitCode(), again.err());
        assertTrue(again.err().contains("already installed"),
                "the skip is reported: " + again.err());
        assertEquals(before, Files.getLastModifiedTime(written),
                "the stored document was not rewritten");
        // A DIFFERENT version is still installed normally — the skip is per type/version.
        Run other = invoke("--install-dictionaries", "--skip-installed", "--dictionaries-dir",
                store().toString(), "--unii", uniiRawDir("5Sep2026").toString());
        assertEquals(0, other.exitCode(), other.err());
        assertTrue(
                Files.isRegularFile(
                        store().resolve("unii").resolve("5Sep2026").resolve("unii.json")),
                "a version not yet in the store installs despite --skip-installed");
    }


    /**
     * D4 fallback: with no {@code --dictionaries-dir} and no {@code COREJ_DICTIONARIES_DIR},
     * install mode targets the {@code corej.dictionariesDir} system property (then
     * {@code ./dictionaries}) — resolved as a plain path, since install mode creates its target.
     * The env tier, which ranks above the property, is
     * {@link #theEnvTierRanksBetweenTheFlagAndTheSystemProperty}.
     */
    @Test
    void installFallsBackToTheSystemPropertyTarget() throws Exception
    {
        System.setProperty(DictionaryDirectoryResolver.SP_DIR, store().toString());

        Run run = invoke("--install-dictionaries", "--unii", uniiRawDir("4Aug2026").toString());

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(
                Files.isRegularFile(
                        store().resolve("unii").resolve("4Aug2026").resolve("unii.json")),
                "the property-named store must be created and written");
    }


    /**
     * F67 (Wf-P3), D4's env tier: {@code COREJ_DICTIONARIES_DIR} names the install target when no
     * {@code --dictionaries-dir} is given, outranks the {@code corej.dictionariesDir} system
     * property, is outranked by the flag, and a blank value counts as unset. A JVM cannot set its
     * own environment (and {@link #noAmbientDictionaryStoreMayBeConfigured} requires it unset), so
     * the lookup is a fake handed to {@code installTargetDir}.
     */
    @Test
    void theEnvTierRanksBetweenTheFlagAndTheSystemProperty() throws Exception
    {
        Path fromEnv = tempDir.resolve("from-env");
        Path fromProperty = tempDir.resolve("from-property");
        java.util.function.UnaryOperator<String> env = aName -> DictionaryDirectoryResolver.ENV_DIR
                .equals(aName) ? fromEnv.toString() : null;
        java.util.function.UnaryOperator<String> blankEnv = aName -> " ";
        CdiscValidate.Args noFlag = new CdiscValidate.Args();
        CdiscValidate.Args flag = new CdiscValidate.Args();
        flag.dictionariesDir = store().toString();
        System.setProperty(DictionaryDirectoryResolver.SP_DIR, fromProperty.toString());

        assertEquals(fromEnv, installTargetDir(noFlag, env), "the env tier beats the property");
        assertEquals(store(), installTargetDir(flag, env), "the flag beats the env tier");
        assertEquals(fromProperty, installTargetDir(noFlag, blankEnv),
                "a blank env value is unset: the property tier answers");
    }


    private static Path installTargetDir(CdiscValidate.Args aArgs,
            java.util.function.UnaryOperator<String> aEnv)
        throws Exception
    {
        java.lang.reflect.Method m = CdiscValidate.class.getDeclaredMethod("installTargetDir",
                CdiscValidate.Args.class, java.util.function.UnaryOperator.class);
        m.setAccessible(true);
        return (Path) m.invoke(null, aArgs, aEnv);
    }


    /**
     * F66 (Wf-P2), D3's post-install check: a type the installer REPORTS installed while no
     * dictionary file exists in the target store is an error line and exit 1 — and the summary
     * still prints. The real installer never does this, so the fake factory builds a real one
     * pointed at another directory: the report says installed, the CLI's store stays empty.
     */
    @Test
    void anInstallReportedWithNoFileInTheStoreIsAnErrorAndExitsOne() throws Exception
    {
        Path elsewhere = tempDir.resolve("elsewhere");
        CdiscValidate cli = new CdiscValidate(OfflineCli.DENIED, OfflineCli.NO_ARCHIVE,
                (aTarget, aDryRun, aSkipInstalled) -> new DictionaryInstaller(elsewhere, aDryRun,
                        aSkipInstalled),
                net.cumba.cdisc.metadata.store.seed.StoreCodetablesUpdate::update);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code;
        try (PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8))
        {
            CdiscValidate.Args args = CdiscValidate.Args.parse(new String[]
            {
                    "--install-dictionaries", "--dictionaries-dir", store().toString(), "--unii",
                    uniiRawDir("4Aug2026").toString()
            }, e);
            java.lang.reflect.Method install = CdiscValidate.class.getDeclaredMethod(
                    "installDictionaries", CdiscValidate.Args.class, PrintStream.class);
            install.setAccessible(true);
            code = (int) install.invoke(cli, args, e);
        }
        String stderr = err.toString(StandardCharsets.UTF_8);

        assertTrue(
                Files.isRegularFile(
                        elsewhere.resolve("unii").resolve("4Aug2026").resolve("unii.json")),
                "precondition: the fake's installer wrote its document, elsewhere: " + stderr);
        assertEquals(1, code, stderr);
        assertTrue(stderr.contains("Error: unii 4Aug2026 was reported installed but no dictionary "
                + "file exists at " + store().resolve("unii").resolve("4Aug2026")), stderr);
        assertTrue(stderr.contains("Dictionaries installed into " + store() + ": "), stderr);
    }


    /**
     * Wiring smoke test: each installer-input option must route to its own converter. An empty
     * distribution can never install — the converter either reports "no version" (skipped, exit 0)
     * or rejects the layout (exit 1) — but both prove the dispatch, and a write must never happen.
     */
    @org.junit.jupiter.params.ParameterizedTest(name = "--{0} routes to its converter")
    @org.junit.jupiter.params.provider.ValueSource(strings =
    {
            "meddra", "whodrug", "loinc", "medrt", "unii", "snomed", "neoplasm", "hgnc"
    })
    void eachInstallerInputRoutesToItsConverter(String type) throws Exception
    {
        Path raw = Files.createDirectories(tempDir.resolve("empty-" + type));

        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--" + type, raw.toString());

        assertTrue(run.exitCode() == 0 || run.exitCode() == 1,
                "empty raw dir must end in a skip or a named failure, got " + run.exitCode() + ": "
                        + run.err());
        assertFalse(Files.exists(store().resolve(type)), "nothing may be written");
    }


    /** Two standalone maintenance modes in one invocation is a contradiction — usage error. */
    @Test
    void installAndSeedCacheAreMutuallyExclusive() throws Exception
    {
        Run run = invoke("--install-dictionaries", "--seed-cache", "--dictionaries-dir",
                store().toString(), "--unii", uniiRawDir("4Aug2026").toString());

        assertEquals(2, run.exitCode());
        assertTrue(run.err().contains("mutually exclusive"), run.err());
    }

    // ------------------------------------------------------------------
    // Validate mode: the promoted options stay inert, the store options wire through
    // ------------------------------------------------------------------


    /**
     * D1: outside install mode the promoted raw-distribution options keep their pre-promotion
     * behaviour bit-for-bit — accepted, and reported in the "ignoring unsupported options" note —
     * so Python-CLI invocations are unaffected. The run here stops at the define.xml existence
     * check (exit 2), proving the options changed nothing before it.
     */
    @Test
    void promotedInstallerInputsAreReportedIgnoredInAValidateRun() throws Exception
    {
        Run run = invoke("--meddra", "/some/meddra", "--snomed", "/some/snomed", "-dxp",
                tempDir.resolve("no-define.xml").toString());

        assertEquals(2, run.exitCode(), "the run proceeds to (and fails) input validation");
        assertTrue(run.err().contains("Note: ignoring unsupported options"), run.err());
        assertTrue(run.err().contains("--meddra"), run.err());
        assertTrue(run.err().contains("--snomed"), run.err());
        assertTrue(run.err().contains("define.xml not found"), run.err());
    }


    /** The legacy SNOMED compat trio stays in the sink, ignored as before. */
    @Test
    void theSnomedCompatOptionsStayIgnored() throws Exception
    {
        Run run = invoke("--snomed-version", "X", "--snomed-edition", "Y", "--snomed-url", "Z",
                "-dxp", tempDir.resolve("no-define.xml").toString());

        assertEquals(2, run.exitCode());
        assertTrue(run.err().contains("Note: ignoring unsupported options"), run.err());
        assertTrue(run.err().contains("--snomed-version"), run.err());
    }


    /**
     * ⛔ Batch B1 — {@code --dictionaries-dir} is carried per-run as
     * {@code StudyValidationParams#dictionariesDir()}, the resolver's TOP-precedence explicit
     * argument. It must NOT be smuggled through the {@code corej.dictionariesDir} system property:
     * the resolver ranks that below {@code COREJ_DICTIONARIES_DIR}, which every Docker image sets,
     * so a sysprop pass-through made the flag silently lose to the container default — install
     * wrote where you asked and validate read somewhere else. (The decisive
     * with-the-env-var-actually-SET case lives with the service:
     * {@code StudyValidationServiceDictionaryDirTest}.)
     */
    @Test
    void dictionariesDirIsCarriedAsAParamsFieldNotASystemProperty() throws Exception
    {
        CdiscValidate.Args a = CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "--dictionaries-dir", store().toString()
        }, new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

        assertEquals(store().toString(), CdiscValidate
                .toParams(a, new net.cumba.datatable.manager.local.LocalDataTableManager(), _ ->
                {
                }).dictionariesDir(),
                "the flag must reach the service as the explicit params field");

        Run run = invoke("--dictionaries-dir", store().toString(), "-dxp",
                tempDir.resolve("no-define.xml").toString());
        assertEquals(2, run.exitCode(), "stops at input validation");
        assertNull(System.getProperty(DictionaryDirectoryResolver.SP_DIR),
                "the flag must no longer leak into the process-wide system property, where it "
                        + "would rank BELOW the env var");
    }


    /** The version-select options parse into the per-type request map, keyed by house type. */
    @Test
    void versionSelectOptionsFeedTheRequestMap()
    {
        CdiscValidate.Args a = CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "--meddra-version", "27.0", "--whodrug-version", "SEP_2020",
                "--loinc-version", "2.80", "--medrt-version", "2026.07.06", "--unii-version",
                "4Aug2026", "--snomed-version-select", "2024-09-01", "--neoplasm-version",
                "2026-03-27", "--hgnc-version", "2026-10-23"
        }, new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

        assertEquals(Map.of("meddra", "27.0", "whodrug", "SEP_2020", "loinc", "2.80", "medrt",
                "2026.07.06", "unii", "4Aug2026", "snomed", "2024-09-01", "neoplasm", "2026-03-27",
                "hgnc", "2026-10-23"), a.dictionaryVersions());
    }


    /** The Python-compat {@code --snomed-version} must NOT feed the request map. */
    @Test
    void theCompatSnomedVersionDoesNotSelectAVersion()
    {
        CdiscValidate.Args a = CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "--snomed-version", "20240901"
        }, new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

        assertTrue(a.dictionaryVersions().isEmpty(), a.dictionaryVersions().toString());
    }

    // ------------------------------------------------------------------
    // D13 surface 5 — the stderr Dictionary basis line
    // ------------------------------------------------------------------


    /**
     * A run whose dictionary rule cannot be answered (nothing installed) must say so on stderr in
     * one line; a run with no dictionary rules must not. Both need a real validation, so an
     * unreachable CDISC Library skips the assertion (infrastructure, not behaviour) — the pattern
     * of the other end-to-end CLI tests.
     */
    @Test
    void aDegradedRunPrintsTheDictionaryBasisLineToStderr() throws Exception
    {
        Integer rc = runMinimalPackage(
                """
                        {
                          "rules": {
                            "u1": {
                              "id": "u1",
                              "Core": {"Id": "CORE-DICT-001"},
                              "Executability": "Fully Executable",
                              "Bindings": [{"name": "$terms", "expression":
                                  "valid_external_dictionary_value(USUBJID, external_dictionary_type=\\"meddra\\", dictionary_term_type=\\"PT\\")"}],
                              "Check": {"expression": "not empty($terms)"}
                            }
                          }
                        }
                        """,
                basisErr);

        // ⚠ `if (rc == null) return;` here reported PASSED with no assertion having executed —
        // a green non-test, and the reason the whole tail of run(Args,PrintStream) after the
        // engine call was unpinned. An assumption reports the same run as SKIPPED, which is what
        // "the Library was unreachable" actually is.
        org.junit.jupiter.api.Assumptions.assumeTrue(rc != null,
                "CDISC Library unreachable — the degraded-run case needs a real validation");
        assertEquals(0, rc.intValue(), basisErr.toString(StandardCharsets.UTF_8));
        String err = basisErr.toString(StandardCharsets.UTF_8);
        assertTrue(err.contains("Dictionary basis: "), err);
        assertTrue(err.contains("0 of 1 dictionary rules in this run were answerable"), err);
    }


    @Test
    void aHealthyRunPrintsNoBasisLine() throws Exception
    {
        Integer rc = runMinimalPackage("""
                {
                  "rules": {
                    "u1": {
                      "id": "u1",
                      "Core": {"Id": "CORE-TEST-001"},
                      "Check": {"expression": "var_exists(\\"USUBJID\\")"}
                    }
                  }
                }
                """, basisErr);

        org.junit.jupiter.api.Assumptions.assumeTrue(rc != null,
                "CDISC Library unreachable — the healthy-run case needs a real validation");
        assertEquals(0, rc.intValue(), basisErr.toString(StandardCharsets.UTF_8));
        assertFalse(basisErr.toString(StandardCharsets.UTF_8).contains("Dictionary basis:"),
                "no dictionary rule in the run — the line must not appear");
    }

    private final ByteArrayOutputStream basisErr = new ByteArrayOutputStream();

    /**
     * Runs a one-rule sdtmig-3-4 package against the bundled dm/vs CSVs; returns the exit code, or
     * {@code null} when the CDISC Library was unreachable (network-dependent infrastructure).
     */
    private @org.jspecify.annotations.Nullable Integer runMinimalPackage(String rulesJson,
            ByteArrayOutputStream errBuf)
        throws Exception
    {
        Path source = Files.createDirectory(tempDir.resolve("src-" + System.nanoTime()));
        for (String csv : new String[]
        {
                "dm.csv", "vs.csv"
        })
        {
            try (var in = CdiscValidateInstallDictionariesTest.class.getResourceAsStream("/" + csv))
            {
                org.junit.jupiter.api.Assertions.assertNotNull(in);
                Files.copy(in, source.resolve(csv));
            }
        }
        Path rulesDir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        Path rulesFile = rulesDir.resolve("rules-sdtmig-3-4.json");
        Files.writeString(rulesFile, rulesJson);
        new net.cumba.corej.core.RulePackageManifest("test",
                java.util.List.of(new net.cumba.corej.core.RulePackageManifest.Entry(
                        rulesFile.getFileName().toString(), "CDISC", "sdtmig", "3-4", 1,
                        java.util.List.of()))).writeTo(rulesDir);

        try (PrintStream o = new PrintStream(new ByteArrayOutputStream(), true,
                StandardCharsets.UTF_8);
                PrintStream e = new PrintStream(errBuf, true, StandardCharsets.UTF_8))
        {
            return OfflineCli.run(new String[]
            {
                    "-d", source.toString(), "-o", tempDir.resolve("rep.json").toString(), "-rp",
                    "sdtmig-3-4", "-mp", "sdtmig/3-4", "--rules-dir", rulesDir.toString()
            }, o, e);
        }
        catch (RuntimeException ex)
        {
            // Library API may be unreachable; skip rather than fail on infrastructure.
            String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
            if (!msg.contains("cdisc") && !msg.contains("library") && !msg.contains("network")
                    && !msg.contains("timeout") && !msg.contains("connect"))
            {
                throw ex;
            }
            return null;
        }
    }


    /**
     * PLAN-dictionary-backed-formats B4: the install mode names every MedDRA / WHODrug version
     * still in house format 1 (no decodes section) — one line each; the other types (whose format-1
     * files already decode) are never named. PLAN-engine-corpus-unowned-gaps UG-D3: a MedDRA file
     * of house format 2 is named too (no LLT level, so no LLT checks), with the remedy that is not
     * swallowed by {@code --skip-installed}; a format-2 WHODrug file and a format-3 MedDRA file are
     * not.
     */
    @Test
    void houseFormat1MeddraAndWhodrugFilesAreNamed_oneLineEach(@TempDir Path aStore)
        throws IOException
    {
        writeHouse(aStore, "meddra", "26.0", "{\"type\":\"meddra\",\"levels\":{}}");
        writeHouse(aStore, "meddra", "27.1", "{\"type\":\"meddra\",\"house_format\":2}");
        writeHouse(aStore, "meddra", "28.0", "{\"type\":\"meddra\",\"house_format\":3}");
        writeHouse(aStore, "whodrug", "SEP_2020", "{\"type\":\"whodrug\"}");
        writeHouse(aStore, "whodrug", "SEP_2024", "{\"type\":\"whodrug\",\"house_format\":2}");
        writeHouse(aStore, "loinc", "2.80", "{\"type\":\"loinc\"}");

        java.util.List<String> warnings = CdiscValidate.houseFormat1Warnings(aStore);

        assertEquals(3, warnings.size(), warnings.toString());
        assertTrue(
                warnings.get(0).startsWith(
                        "meddra 26.0 is house format 1 — re-install it " + "(--meddra <dir>)"),
                warnings.toString());
        assertEquals("meddra 27.1 is house format 2: no LLT checks — re-install it (--meddra <dir>,"
                + " without --skip-installed)", warnings.get(1));
        assertTrue(warnings.get(2).startsWith("whodrug SEP_2020 is house format 1"),
                warnings.toString());
        assertEquals(java.util.List.of(),
                CdiscValidate.houseFormat1Warnings(aStore.resolve("no-such-store")));
    }


    /**
     * B-T review lane 2 L3: an unreadable file is named on its own line and the scan goes on —
     * before, its IOException ended the scan of the type's other versions (logged at DEBUG only).
     */
    @Test
    void anUnreadableHouseFileIsNamed_andTheOtherVersionsAreStillScanned(@TempDir Path aStore)
        throws IOException
    {
        writeHouse(aStore, "meddra", "25.0", "{ truncated");
        Path gz = aStore.resolve("meddra").resolve("25.1");
        Files.createDirectories(gz);
        Files.writeString(gz.resolve("meddra.json.gz"), "not gzip");
        writeHouse(aStore, "meddra", "26.0", "{\"type\":\"meddra\",\"levels\":{}}");

        java.util.List<String> warnings = CdiscValidate.houseFormat1Warnings(aStore);

        assertEquals(3, warnings.size(), warnings.toString());
        assertTrue(
                warnings.get(0).startsWith("could not read ") && warnings.get(0).contains("25.0")
                        && warnings.get(0).endsWith("its house format is unknown"),
                warnings.toString());
        assertTrue(
                warnings.get(1).startsWith("could not read ") && warnings.get(1).contains("25.1"),
                warnings.toString());
        assertTrue(warnings.get(2).startsWith("meddra 26.0 is house format 1"),
                "the scan went on past the unreadable files: " + warnings);
    }

    // ------------------------------------------------------------------
    // FL-a: the two skip reasons, a gzipped document, the provenance and stale-format lines, a
    // store root that cannot be created, and the CWD default target
    // ------------------------------------------------------------------


    /**
     * A bare licensed type and bare LOINC are skipped with DIFFERENT reasons: LOINC names its free
     * account, the licensed types name the user's own licence.
     */
    @Test
    void aBareLicensedTypeAndBareLoincAreSkippedEachWithItsOwnReason() throws Exception
    {
        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--meddra", "--loinc");

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(run.err().contains("skipped: meddra: no local distribution path given — "
                + "this dictionary is supplied under your own licence; pass --meddra <dir>"),
                run.err());
        assertTrue(run.err().contains("skipped: loinc: no local distribution path given — "
                + "downloading LOINC needs a free loinc.org account"), run.err());
    }


    /**
     * A large document is written gzipped, and the post-install check accepts the {@code .json.gz}
     * file as the installed document; the provenance file is named.
     */
    @Test
    void aGzippedDocumentCountsAsInstalled() throws Exception
    {
        Path raw = Files.createDirectories(tempDir.resolve("raw-large"));
        StringBuilder records = new StringBuilder("UNII\tDISPLAY_NAME\tMF\tINCHIKEY\n");
        for (int i = 0; i < 30_000; i++)
        {
            records.append(String.format(Locale.ROOT,
                    "U%09d\tSYNTHETIC SUBSTANCE WITH A LONG DISPLAY NAME %d\tC%dH%dO4\t\n", i, i, i,
                    i));
        }
        Files.writeString(raw.resolve("UNII_Records_4Aug2026.txt"), records,
                StandardCharsets.UTF_8);

        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--unii", raw.toString());

        assertEquals(0, run.exitCode(), run.err());
        Path version = store().resolve("unii").resolve("4Aug2026");
        assertTrue(Files.isRegularFile(version.resolve("unii.json.gz")),
                "a large document is written gzipped");
        assertFalse(Files.exists(version.resolve("unii.json")));
        assertFalse(run.err().contains("was reported installed but no dictionary file exists"),
                run.err());
        assertTrue(run.err().contains("  provenance: " + store().resolve("SOURCES.md")), run.err());
    }


    /** A MedDRA version still in house format 1 is named on a warning line after the install. */
    @Test
    void anInstallNamesAnOlderHouseFormatAlreadyInTheStore() throws Exception
    {
        writeHouse(store(), "meddra", "26.0", "{\"type\":\"meddra\",\"levels\":{}}");

        Run run = invoke("--install-dictionaries", "--dictionaries-dir", store().toString(),
                "--unii", uniiRawDir("4Aug2026").toString());

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(run.err().contains("  warning: meddra 26.0 is house format 1"), run.err());
    }


    /**
     * A store root that cannot be created fails the whole install with exit 1 and one error line —
     * there is nothing partial to summarise.
     */
    @Test
    void aStoreRootThatCannotBeCreatedFailsTheInstall() throws Exception
    {
        Path blocker = Files.writeString(tempDir.resolve("a-file"), "x");

        Run run = invoke("--install-dictionaries", "--dictionaries-dir",
                blocker.resolve("store").toString(), "--unii", uniiRawDir("4Aug2026").toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().startsWith("Error: dictionary install failed: "), run.err());
        assertFalse(run.err().contains("Dictionaries installed into"), run.err());
    }


    /**
     * With no flag, no environment variable and no system property the target is the CWD-relative
     * default; a dry run names it and writes nothing there.
     */
    @Test
    void withNothingConfiguredADryRunTargetsTheWorkingDirectoryDefault() throws Exception
    {
        Run run = invoke("--install-dictionaries", "--dry-run", "--unii",
                uniiRawDir("4Aug2026").toString());

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(
                run.err()
                        .contains("Dictionary install (dry run) into "
                                + Path.of(DictionaryDirectoryResolver.DEFAULT_DIR) + ": "),
                run.err());
        assertFalse(Files.exists(Path.of(DictionaryDirectoryResolver.DEFAULT_DIR)),
                "a dry run writes nothing, not even the default directory");
    }


    private static void writeHouse(Path aStore, String aType, String aVersion, String aJson)
        throws IOException
    {
        Path dir = Files.createDirectories(aStore.resolve(aType).resolve(aVersion));
        Files.writeString(dir.resolve(aType + ".json"), aJson);
    }
}
