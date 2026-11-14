package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests for {@link CdiscValidate}'s {@code --remote} mode against a stub REST server.
 */
@org.junit.jupiter.api.extension.ExtendWith(WorkingDirectoryStaysCleanExtension.class)
@org.junit.jupiter.api.extension.ExtendWith(HomeStaysCleanExtension.class)
class CdiscValidateRemoteTest
{

    private static final String REPORT = "{\"Conformance_Details\":{\"Standard\":\"SDTMIG\"},\"Issue_Details\":[]}";

    private static final String REPORT_V2 = "{\"Report_Version\":\"2.0\",\"Findings\":[]}";

    private HttpServer server;

    private final AtomicInteger uploads = new AtomicInteger();

    private final AtomicReference<String> startBody = new AtomicReference<>();

    private final ConcurrentLinkedQueue<String> authHeaders = new ConcurrentLinkedQueue<>();

    private volatile String runStatus = "SUCCEEDED";

    /** The status payload's {@code message}. */
    private volatile String statusMessage = "boom";

    /** The status payload's {@code failureKind}, or {@code null} to leave the key out. */
    private volatile String statusFailureKind;

    /** Statuses served before {@link #runStatus}, one per poll; empty serves {@code runStatus}. */
    private final ConcurrentLinkedQueue<String> statusSequence = new ConcurrentLinkedQueue<>();

    /** The v1 report body the stub serves; a test may swap in a degraded one. */
    private volatile String reportBody = REPORT;

    /** The {@code GET /api/info} status the stub answers. */
    private volatile int infoStatus = 200;

    /** The {@code GET /api/info} body the stub serves: by default all six capabilities. */
    private volatile String infoBody = "{\"service\":\"corej-rest\",\"version\":\"0.6.0\","
            + "\"capabilities\":[\"collectedDates.monthNames\",\"collectedDates.layouts\","
            + "\"collectedDates.unknownTokens\",\"datasetDomains\",\"cdashScenarios\","
            + "\"ctPackages\"]}";

    /** How many {@code GET /api/info} requests the stub answered. */
    private final AtomicInteger infoRequests = new AtomicInteger();

    /** How many requests of any kind reached the stub. */
    private final AtomicInteger requests = new AtomicInteger();

    /** Every request the stub received, as {@code METHOD path}, in order. */
    private final ConcurrentLinkedQueue<String> requestLog = new ConcurrentLinkedQueue<>();

    @BeforeEach
    void startServer() throws IOException
    {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/", new StubHandler());
        server.start();
    }


    @AfterEach
    void stopServer()
    {
        if (server != null)
        {
            server.stop(0);
        }
        System.clearProperty(RemoteConfig.PROP_URL);
        System.clearProperty(RemoteConfig.PROP_TOKEN);
    }


    private String baseUrl()
    {
        return "http://localhost:" + server.getAddress().getPort();
    }


    private static int run(String... args) throws Exception
    {
        PrintStream sink = new PrintStream(new ByteArrayOutputStream(), true,
                StandardCharsets.UTF_8);
        return OfflineCli.run(args, sink, sink);
    }


    /** Runs and captures stderr so note / error text can be asserted. */
    private static RunResult runCapturingErr(String... args) throws Exception
    {
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(new ByteArrayOutputStream(), true,
                StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBuf, true, StandardCharsets.UTF_8);
        int code = OfflineCli.run(args, out, err);
        return new RunResult(code, errBuf.toString(StandardCharsets.UTF_8));
    }

    private record RunResult(int code, String err)
    {
    }

    private static Path studyDir(Path tmp, String... files) throws IOException
    {
        return studyDirNamed(tmp, "study", files);
    }


    private static Path studyDirNamed(Path tmp, String name, String... files) throws IOException
    {
        Path dir = Files.createDirectory(tmp.resolve(name));
        for (String f : files)
        {
            Files.writeString(dir.resolve(f), "STUDYID,USUBJID\n1,1\n");
        }
        return dir;
    }


    @Test
    void uploadsRunsAndWritesReport(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv", "ae.csv");
        Path out = tmp.resolve("report.json");

        int code = run("--remote", baseUrl(), "-d", data.toString(), "-o", out.toString(), "-rp",
                "cdisc-sdtmig-3-4");

        assertEquals(0, code);
        assertEquals(2, uploads.get());
        assertTrue(Files.readString(out).contains("Conformance_Details"));
        // ⚑ Plan 2 (R5): 'standard' / 'version' left the wire; 'rulesPackages' is what now carries
        // the run's selection to the server, and the subject — the CLI forwards it — is the same.
        assertTrue(startBody.get().contains("\"rulesPackages\":[\"cdisc-sdtmig-3-4\"]"),
                startBody.get());
    }


    /**
     * Phase 9 batch B11 — D13 surface 5 holds in remote mode too: when the fetched report carries a
     * {@code Dictionary_Basis} (a degraded run), the same one-line stderr notice the local path
     * prints must appear; a healthy report (the default stub body) prints none.
     */
    @Test
    void remoteRunPrintsTheDictionaryBasisLineWhenTheReportCarriesOne(@TempDir Path tmp)
        throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        RunResult healthy = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("healthy.json").toString());
        assertEquals(0, healthy.code());
        assertFalse(healthy.err().contains("Dictionary basis:"),
                "a healthy remote report must not fabricate a basis line: " + healthy.err());

        reportBody = "{\"Conformance_Details\":{\"Standard\":\"SDTMIG\",\"Dictionary_Basis\":"
                + "\"external dictionaries degraded: 0 of 1 dictionary rules in this run were "
                + "answerable, the rest SKIPPED.\"},\"Issue_Details\":[]}";
        RunResult degraded = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("degraded.json").toString());
        assertEquals(0, degraded.code());
        assertTrue(
                degraded.err().contains("Dictionary basis: external dictionaries degraded: 0 of 1"),
                "the degradation must reach stderr in remote mode too: " + degraded.err());
    }


    /**
     * PLAN-corej-engine-sdtm-increment-gaps G-350 (V1 / V3, remote arm): the report's
     * {@code Codetables} note (a codetable rule SKIPPED for the store) reaches stderr as the
     * {@code Codetables:} line; a report without it prints none.
     */
    @Test
    void remoteRunPrintsTheCodetablesLineWhenTheReportCarriesOne(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        RunResult healthy = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("healthy.json").toString());
        assertEquals(0, healthy.code());
        assertFalse(healthy.err().contains("Codetables:"), healthy.err());

        reportBody = "{\"Conformance_Details\":{\"Standard\":\"SDTMIG\",\"Codetables\":"
                + "\"no codetables are seeded: put the CDISC codetable files in a folder and"
                + " re-seed with it\"},\"Issue_Details\":[]}";
        RunResult unseeded = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("unseeded.json").toString());
        assertEquals(0, unseeded.code());
        assertTrue(
                unseeded.err()
                        .contains("Codetables: no codetables are seeded: put the CDISC"
                                + " codetable files in a folder and re-seed with it"),
                unseeded.err());
    }


    /**
     * PLAN-report-conformance-fields P14 / R7 (remote arm): the CT declaration mismatch is the
     * second run-level note the local path prints, and it reaches stderr in remote mode the same
     * way the dictionary basis does — from {@code Conformance_Details/CT_Declaration_Mismatch} of
     * the fetched report. The default (healthy) stub body prints none.
     */
    @Test
    void remoteRunPrintsTheCtDeclarationMismatchLineWhenTheReportCarriesOne(@TempDir Path tmp)
        throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        RunResult healthy = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("healthy.json").toString());
        assertEquals(0, healthy.code());
        assertFalse(healthy.err().contains("CT selection:"),
                "an agreeing remote report must not fabricate a mismatch line: " + healthy.err());

        reportBody = "{\"Conformance_Details\":{\"Standard\":\"SDTMIG\","
                + "\"CT_Declaration_Mismatch\":\"define declares sdtmct-2023-12-15; run used "
                + "sdtmct-2024-09-27\"},\"Issue_Details\":[]}";
        RunResult degraded = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("mismatch.json").toString());
        assertEquals(0, degraded.code());
        assertTrue(
                degraded.err()
                        .contains("CT selection: define declares "
                                + "sdtmct-2023-12-15; run used sdtmct-2024-09-27"),
                "the mismatch must reach stderr in remote mode too: " + degraded.err());
    }


    /**
     * PLAN-report-conformance-fields review M1: {@code -me} and {@code -sl} used to be DROPPED from
     * the remote request, so a remote run silently took the server's defaults while the local run
     * honoured them. Both now travel: the cap as a number, the threshold as its JSON display value.
     * The T1-3 warning for {@code "(N, False)"} holds in remote mode too.
     */
    @Test
    void remoteRequestCarriesTheCapAndTheSeverityThreshold(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("o.json").toString(), "-me", "(2, False)", "-sl", "Error");

        assertEquals(0, res.code());
        assertTrue(startBody.get().contains("\"maxErrorsPerRule\":2"), startBody.get());
        assertTrue(startBody.get().contains("\"severityThreshold\":\"Error\""), startBody.get());
        assertTrue(res.err().contains("Warning: --max-errors-per-rule (2, False)"), res.err());

        // Neither field is fabricated when neither option is given.
        startBody.set(null);
        assertEquals(0, run("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("o2.json").toString()));
        assertFalse(startBody.get().contains("maxErrorsPerRule"), startBody.get());
        assertFalse(startBody.get().contains("severityThreshold"), startBody.get());
    }


    /**
     * Review M1's sweep: the options that only a LOCAL engine can honour say so in remote mode
     * instead of vanishing — the same shape as the {@code -vx} and {@code -ct} notes.
     */
    @Test
    void localOnlyOptionsAreNotedInRemoteMode(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("o.json").toString(), "--rules-dir", tmp.toString(), "--runtime-report",
                tmp.resolve("rt.csv").toString(), "--meddra-version", "27.0");

        assertEquals(0, res.code());
        assertTrue(res.err().contains("Note: --rules-dir names a local rules directory"),
                res.err());
        assertTrue(res.err().contains("Note: --runtime-report"), res.err());
        assertTrue(res.err().contains("Note: --dictionaries-dir and the --<dictionary>-version"),
                res.err());
        assertFalse(Files.exists(tmp.resolve("rt.csv")), "no runtime CSV is written remotely");

        // Review round 2 L4: --dictionaries-dir ALONE (no --<dictionary>-version) trips the same
        // Note — the condition's first arm, which the run above satisfies only through its second.
        RunResult dirOnly = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("o2.json").toString(), "--dictionaries-dir", tmp.toString());
        assertEquals(0, dirOnly.code());
        assertTrue(
                dirOnly.err().contains("Note: --dictionaries-dir and the --<dictionary>-version"),
                dirOnly.err());
        assertFalse(startBody.get().contains(tmp.toString()),
                "the local dictionaries path must not travel to the server: " + startBody.get());
    }


    @Test
    void json2FormatFetchesV2ReportAndWritesV2File(@TempDir Path tmp) throws Exception
    {
        // --output-format json2 in remote mode fetches GET /report-v2 and writes <base>.v2.json.
        Path data = studyDir(tmp, "dm.csv");
        Path out = tmp.resolve("report.json");

        int code = run("--remote", baseUrl(), "-d", data.toString(), "-of", "json2", "-o",
                out.toString());

        assertEquals(0, code);
        Path v2 = tmp.resolve("report.v2.json");
        assertTrue(Files.exists(v2), "json2 remote run must write <base>.v2.json");
        assertTrue(Files.readString(v2).contains("Report_Version"), Files.readString(v2));
        assertFalse(Files.exists(out),
                "v1 report.json must not be written when only json2 requested");
    }

    /** The month-name table of a Spanish study, January first. */
    private static final String SPANISH = "ENE,FEB,MAR,ABR,MAY,JUN,JUL,AGO,SEP,OCT,NOV,DIC";

    /** The month-name table of a German study, January first. */
    private static final String GERMAN = "JAN,FEB,MRZ,APR,MAI,JUN,JUL,AUG,SEP,OKT,NOV,DEZ";

    /** The posted check-run request, parsed. */
    private JsonNode postedRequest() throws IOException
    {
        String body = startBody.get();
        assertNotNull(body, "the check run was never started");
        return new ObjectMapper().readTree(body);
    }


    /**
     * {@code PLAN-feature-remote-collected-date-convention} CDC-T1: the collected-date convention
     * is forwarded as the request's {@code collectedDates} — one month-name table per
     * {@code --date-month-names}, the layouts, and the unknown-part tokens of only the parts the
     * user named ({@code year=} declares none) — after one {@code GET /api/info}, before the
     * session is created.
     */
    @Test
    void collectedDateConventionIsForwarded(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "mb.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--date-month-names", SPANISH, "--date-month-names", GERMAN, "--date-layout",
                "DD.MM.YYYY", "--date-unknown-token", "day=UN", "--date-unknown-token", "year=",
                "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code(), res.err());
        JsonNode expected = new ObjectMapper().readTree("{\"monthNames\": [[\"ENE\", \"FEB\","
                + " \"MAR\", \"ABR\", \"MAY\", \"JUN\", \"JUL\", \"AGO\", \"SEP\", \"OCT\","
                + " \"NOV\", \"DIC\"], [\"JAN\", \"FEB\", \"MRZ\", \"APR\", \"MAI\", \"JUN\","
                + " \"JUL\", \"AUG\", \"SEP\", \"OKT\", \"NOV\", \"DEZ\"]], \"layouts\":"
                + " [\"DD.MM.YYYY\"], \"unknownTokens\": {\"day\": [\"UN\"], \"year\": []}}");
        assertEquals(expected, postedRequest().get("collectedDates"));
        assertFalse(postedRequest().has("datasetDomains"), startBody.get());
        assertFalse(postedRequest().has("cdashScenarios"), startBody.get());
        assertEquals(1, infoRequests.get());
        assertEquals("GET /api/info", requestLog.peek(),
                "the probe must come before the session is created: " + requestLog);
    }


    /**
     * CDC-T2 (CDC-D2): an undeclared {@code --remote} run puts none of the three keys and asks
     * nothing of {@code /api/info} — its request stays what it was before the forwarding.
     */
    @Test
    void anUndeclaredRunPutsNoDeclarationKeyAndMakesNoProbe(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("o.json").toString());

        assertEquals(0, res.code(), res.err());
        JsonNode req = postedRequest();
        assertFalse(req.has("collectedDates"), startBody.get());
        assertFalse(req.has("datasetDomains"), startBody.get());
        assertFalse(req.has("cdashScenarios"), startBody.get());
        assertEquals(0, infoRequests.get(), "an undeclared run makes no /api/info request");
    }


    /**
     * CDC-T3 (CDC-D1): a server released before the capability list (no {@code capabilities} key)
     * would ignore the declaration, so the run is refused naming the server's version, the flag and
     * its capability — before any session, upload or check.
     */
    @Test
    void aServerWithoutACapabilityListIsRefused(@TempDir Path tmp) throws Exception
    {
        infoBody = "{\"service\":\"corej-rest\",\"version\":\"0.5.7\"}";
        Path data = studyDir(tmp, "mb.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--date-layout", "DD.MM.YYYY", "-o", tmp.resolve("o.json").toString());

        assertEquals(2, res.code(), res.err());
        assertTrue(res.err().contains("Error: the server at " + baseUrl()
                + " (corej-rest 0.5.7) does not take --date-layout (collectedDates.layouts); run"
                + " locally or upgrade the server."), res.err());
        assertNothingSentButTheProbe();
    }


    /**
     * CDC-T3: a server listing capabilities but not one the run needs is refused naming exactly the
     * flags it lacks — every one of them, and none it takes.
     */
    @Test
    void aServerLackingACapabilityIsRefusedNamingEveryFlagItLacks(@TempDir Path tmp)
        throws Exception
    {
        infoBody = "{\"service\":\"corej-rest\",\"version\":\"0.6.0\",\"capabilities\":"
                + "[\"collectedDates.monthNames\",\"datasetDomains\"]}";
        Path data = studyDir(tmp, "mb.csv");

        RunResult one = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--date-month-names", SPANISH, "--date-layout", "DD.MM.YYYY", "-o",
                tmp.resolve("o.json").toString());
        assertEquals(2, one.code(), one.err());
        assertTrue(one.err().contains("Error: the server at " + baseUrl()
                + " (corej-rest 0.6.0) does not take --date-layout (collectedDates.layouts); run"
                + " locally or upgrade the server."), one.err());
        assertFalse(one.err().contains("--date-month-names ("), one.err());

        RunResult two = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--date-unknown-token", "day=UN", "--dataset-domain", "MB_EXPORT=MB",
                "--cdash-scenario", "LB=LB:Central Processing", "-o",
                tmp.resolve("o2.json").toString());
        assertEquals(2, two.code(), two.err());
        assertTrue(two.err().contains("does not take --date-unknown-token"
                + " (collectedDates.unknownTokens), --cdash-scenario (cdashScenarios); run locally"),
                two.err());
        assertFalse(two.err().contains("--dataset-domain ("), two.err());
        assertNothingSentButTheProbe();
    }


    /**
     * CDC-T3: a server that does not answer {@code GET /api/info} with 200 — or answers it with a
     * body that is not the info object — is refused naming the status, before any upload.
     */
    @Test
    void aServerNotAnsweringTheProbeIsRefused(@TempDir Path tmp) throws Exception
    {
        infoStatus = 404;
        Path data = studyDir(tmp, "mb.csv");

        RunResult notFound = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--date-month-names", SPANISH, "-o", tmp.resolve("o.json").toString());
        assertEquals(2, notFound.code(), notFound.err());
        assertTrue(notFound.err().contains("Error: the server at " + baseUrl()
                + " did not answer GET /api/info (HTTP 404); run locally or upgrade the server."),
                notFound.err());

        infoStatus = 200;
        infoBody = "<html>a proxy login page</html>";
        RunResult unreadable = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--date-month-names", SPANISH, "-o", tmp.resolve("o2.json").toString());
        assertEquals(2, unreadable.code(), unreadable.err());
        assertTrue(unreadable.err().contains("Error: the server at " + baseUrl()
                + " answered GET /api/info with an unreadable body; run locally or upgrade the"
                + " server."), unreadable.err());
        assertNothingSentButTheProbe();
    }


    /**
     * CDC-T3, review finding L-a3: a probe the server (or a proxy in front of it) refuses for want
     * of credentials — 401, 403, 407 — is a credentials problem, not an old server: the refusal
     * names the credential options (the proxy's own for 407) and the body's {@code detail}, as
     * every other call does, and never says to upgrade the server. Exit 2, nothing sent but the
     * probe.
     */
    @Test
    void aProbeRefusedForCredentialsNamesTheCredentials(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "mb.csv");
        String credentials = "; check the credentials: --remote-token, or --remote-user and"
                + " --remote-password.";
        String[][] cases =
        {
                {
                        "401", "{\"detail\":\"the token has expired\"}",
                        " (HTTP 401 - the token has expired)" + credentials
                },
                {
                        "403", "", " (HTTP 403)" + credentials
                },
                {
                        "407", "{\"detail\":\"proxy login required\"}",
                        " (HTTP 407 - proxy login required);"
                                + " a proxy on the way demands its own credentials: check the proxy"
                                + " settings, or run locally."
                }
        };
        for (String[] c : cases)
        {
            infoStatus = Integer.parseInt(c[0]);
            infoBody = c[1];
            RunResult refused = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                    "--date-month-names", SPANISH, "-o",
                    tmp.resolve("o" + c[0] + ".json").toString());
            assertEquals(2, refused.code(), refused.err());
            assertTrue(refused.err().contains(
                    "Error: the server at " + baseUrl() + " did not answer GET /api/info" + c[2]),
                    refused.err());
            assertFalse(refused.err().contains("upgrade the server"), refused.err());
        }
        assertNothingSentButTheProbe();
    }


    /**
     * CDC-T4: a declaration the engine refuses (a month table of eleven names; an alias without a
     * domain) is a usage error before any request — the server sees nothing, not even the probe.
     */
    @Test
    void aRefusedDeclarationSendsNothing(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "mb.csv");

        RunResult eleven = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--date-month-names", "ENE,FEB,MAR,ABR,MAY,JUN,JUL,AGO,SEP,OCT,NOV", "-o",
                tmp.resolve("o.json").toString());
        assertEquals(2, eleven.code(), eleven.err());
        assertTrue(eleven.err().contains("--date-month-names:"), eleven.err());

        RunResult alias = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--dataset-domain", "AE_EXPORT", "-o", tmp.resolve("o2.json").toString());
        assertEquals(2, alias.code(), alias.err());
        assertTrue(alias.err().contains("--dataset-domain:"), alias.err());

        assertEquals(0, requests.get(), "a refused declaration must send nothing: " + requestLog);
    }


    /**
     * CDC-T19 (CDC-X1, CDC-D8): {@code --dataset-domain} and {@code --cdash-scenario} travel as the
     * raw declaration strings, every repetition kept and a scenario name with spaces intact; a
     * server lacking {@code cdashScenarios} is refused naming {@code --cdash-scenario}.
     */
    @Test
    void datasetDomainsAndCdashScenariosAreForwardedAsGiven(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "ae_export.csv", "lb.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--dataset-domain", "AE_EXPORT=AE", "--dataset-domain", "ae_export.csv=AE",
                "--cdash-scenario", "LB=LB:Central Processing", "-o",
                tmp.resolve("o.json").toString());

        assertEquals(0, res.code(), res.err());
        assertTrue(
                startBody.get()
                        .contains("\"datasetDomains\":[\"AE_EXPORT=AE\",\"ae_export.csv=AE\"]"),
                startBody.get());
        assertTrue(startBody.get().contains("\"cdashScenarios\":[\"LB=LB:Central Processing\"]"),
                startBody.get());
        assertFalse(postedRequest().has("collectedDates"), startBody.get());

        infoBody = "{\"service\":\"corej-rest\",\"version\":\"0.6.0\",\"capabilities\":"
                + "[\"collectedDates.monthNames\",\"collectedDates.layouts\","
                + "\"collectedDates.unknownTokens\",\"datasetDomains\"]}";
        startBody.set(null);
        RunResult lacking = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--cdash-scenario", "LB=LB:Central Processing", "-o",
                tmp.resolve("o2.json").toString());
        assertEquals(2, lacking.code(), lacking.err());
        assertTrue(lacking.err().contains("does not take --cdash-scenario (cdashScenarios); run"
                + " locally or upgrade the server."), lacking.err());
        assertNull(startBody.get(), "a refused run must start no check");
    }


    /** After a refused probe: nothing but {@code GET /api/info} reached the server. */
    private void assertNothingSentButTheProbe()
    {
        assertTrue(infoRequests.get() > 0, "the run must have asked /api/info");
        assertEquals(infoRequests.get(), requests.get(),
                "only the probe may reach the server: " + requestLog);
        assertEquals(0, uploads.get());
        assertNull(startBody.get(), "a refused run must start no check");
    }


    @Test
    void xlsxFormatRejectedInRemoteMode(@TempDir Path tmp) throws Exception
    {
        // xlsx has no remote fetch path; it must be rejected (exit 2) rather than writing JSON
        // bytes into a .xlsx file.
        Path data = studyDir(tmp, "dm.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-of", "xlsx",
                "-o", tmp.resolve("o.json").toString());

        assertEquals(2, res.code());
        assertTrue(res.err().contains("xlsx is not supported in --remote mode"), res.err());
        assertEquals(0, uploads.get(), "no upload may happen when the xlsx guard trips");
    }


    @Test
    void sendsBearerAuthHeader(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        Path out = tmp.resolve("report.json");

        int code = run("--remote", baseUrl(), "--remote-token", "tok", "-d", data.toString(), "-o",
                out.toString());

        assertEquals(0, code);
        assertFalse(authHeaders.isEmpty());
        assertTrue(authHeaders.stream().allMatch("Bearer tok"::equals), authHeaders.toString());
    }


    @Test
    void failedRunReturnsNonZeroAndWritesNoReport(@TempDir Path tmp) throws Exception
    {
        runStatus = "FAILED";
        Path data = studyDir(tmp, "dm.csv");
        Path out = tmp.resolve("report.json");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                out.toString());

        assertEquals(1, res.code());
        assertFalse(Files.exists(out));
        // The terminal-but-not-succeeded branch prints "Error: remote run FAILED: <message>".
        assertTrue(res.err().contains("Error: remote run FAILED"), res.err());
        // The stub status payload carries "message":"boom" — it must be appended after ": ".
        assertTrue(res.err().contains(": boom"),
                "failed-run message must be surfaced: " + res.err());
    }


    /**
     * RO-T11 (PLAN-bugfix-archive-run-options-and-remote-exit-code, RO-D10): a remote run the
     * server reports {@code FAILED} with {@code failureKind: INPUT} exits 2, as the same failure
     * locally; EXECUTION, an older server's status without a kind, and CANCELLED stay 1.
     */
    @Test
    void aRemoteRunRefusedForItsInputExitsTwoAsLocally(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        runStatus = "FAILED";
        statusMessage = "library contains no datasets.";
        statusFailureKind = "INPUT";
        RunResult input = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("a.json").toString());
        assertEquals(2, input.code(), input.err());
        assertTrue(input.err().contains("Error: remote run FAILED: library contains no datasets."),
                input.err());

        statusFailureKind = "EXECUTION";
        assertEquals(1, runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("b.json").toString()).code(), "the run broke");
        statusFailureKind = null;
        assertEquals(1, runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("c.json").toString()).code(), "an older server sends no kind");
        runStatus = "CANCELLED";
        statusFailureKind = "INPUT";
        assertEquals(1,
                runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                        tmp.resolve("d.json").toString()).code(),
                "a cancelled run is no input failure");
    }


    /**
     * RO-T11 (e): the declared CDASH scenario the server refuses (D5's CDC-T22 case) exits 2 by its
     * kind; the same message without a kind exits 1 - no message is matched anywhere.
     */
    @Test
    void aRefusedScenarioDeclarationExitsTwoByItsKindNotItsMessage(@TempDir Path tmp)
        throws Exception
    {
        Path data = studyDir(tmp, "lb.csv");
        runStatus = "FAILED";
        statusMessage = "CDASH scenario declaration refused: LB=LB:Nope names no scenario of the"
                + " bound CDASHIG.";
        statusFailureKind = "INPUT";
        RunResult declared = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--cdash-scenario", "LB=LB:Nope", "-o", tmp.resolve("e.json").toString());
        assertEquals(2, declared.code(), declared.err());
        assertTrue(startBody.get().contains("\"cdashScenarios\":[\"LB=LB:Nope\"]"),
                startBody.get());
        assertTrue(declared.err().contains("LB=LB:Nope"), declared.err());

        statusFailureKind = null;
        RunResult noKind = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--cdash-scenario", "LB=LB:Nope", "-o", tmp.resolve("f.json").toString());
        assertEquals(1, noKind.code(), "the same text without a kind: " + noKind.err());
    }


    @Test
    void cancelledRunReturnsOneAndWritesNoReport(@TempDir Path tmp) throws Exception
    {
        runStatus = "CANCELLED";
        Path data = studyDir(tmp, "dm.csv");
        Path out = tmp.resolve("report.json");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                out.toString());

        assertEquals(1, res.code());
        assertFalse(Files.exists(out));
        assertTrue(res.err().contains("Error: remote run CANCELLED"), res.err());
    }


    @Test
    void uriDataRejectedInRemoteMode(@TempDir Path tmp) throws Exception
    {
        // --remote requires a local --data path; a URI is rejected with exit 2 before any upload.
        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", "file:///tmp/whatever", "-o",
                tmp.resolve("o.json").toString());

        assertEquals(2, res.code());
        assertTrue(res.err().contains("--remote requires a local --data path"), res.err());
        assertEquals(0, uploads.get(), "no upload may happen when the URI guard trips");
    }


    @Test
    void missingDataPathReportsErrorAndExitsTwo(@TempDir Path tmp) throws Exception
    {
        Path missing = tmp.resolve("not-there");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", missing.toString(), "-o",
                tmp.resolve("o.json").toString());

        assertEquals(2, res.code());
        assertTrue(res.err().contains("data path not found"), res.err());
    }


    /**
     * {@code PLAN-feature-rest-report-surface} RS1c (C10): {@code -ct} is no longer dropped with a
     * note — it is forwarded as {@code ctPackages}, the list as given, after one
     * {@code GET /api/info} that states the capability; the note names only {@code -ca}. A server
     * that does not state {@code ctPackages} (it would run the define's or the Trial Summary's CT
     * instead) is refused before any upload, naming {@code -ct}.
     */
    @Test
    void controlledTerminologyIsForwardedAsCtPackages(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-ct",
                "sdtmct-2024-03-29", "-ct", "adamct-2024-03-29", "-o",
                tmp.resolve("o.json").toString());

        assertEquals(0, res.code(), res.err());
        assertTrue(
                startBody.get()
                        .contains("\"ctPackages\":[\"sdtmct-2024-03-29\",\"adamct-2024-03-29\"]"),
                startBody.get());
        assertEquals(1, infoRequests.get(), "a -ct run asks /api/info once");
        assertFalse(res.err().contains("-ct"), res.err());
        assertFalse(res.err().contains("server-side configuration"), res.err());

        infoBody = "{\"service\":\"corej-rest\",\"version\":\"0.6.0\",\"capabilities\":"
                + "[\"collectedDates.monthNames\",\"collectedDates.layouts\","
                + "\"collectedDates.unknownTokens\",\"datasetDomains\",\"cdashScenarios\"]}";
        startBody.set(null);
        RunResult lacking = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-ct",
                "sdtmct-2024-03-29", "-o", tmp.resolve("o2.json").toString());
        assertEquals(2, lacking.code(), lacking.err());
        assertTrue(
                lacking.err().contains(
                        "does not take -ct (ctPackages); run locally or upgrade" + " the server."),
                lacking.err());
        assertNull(startBody.get(), "a refused run must start no check");
    }


    /**
     * RV-O13-M-A L2: a repeated or blank {@code -ct} is refused in {@code --remote} mode before any
     * request — the server would refuse the request's {@code ctPackages} with a 400, but only after
     * the session's uploads. The refusal names the flag and the id.
     */
    @Test
    void aRepeatedOrBlankCtIsRefusedBeforeAnyRequest(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");

        RunResult twice = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-ct",
                "sdtmct-2024-03-29", "-ct", "adamct-2024-03-29", "-ct", "sdtmct-2024-03-29", "-o",
                tmp.resolve("o.json").toString());
        assertEquals(2, twice.code(), twice.err());
        assertTrue(twice.err().contains("-ct names 'sdtmct-2024-03-29' twice"), twice.err());

        RunResult blank = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-ct",
                "sdtmct-2024-03-29", "-ct", " ", "-o", tmp.resolve("o2.json").toString());
        assertEquals(2, blank.code(), blank.err());
        assertTrue(blank.err().contains("was given a blank package id"), blank.err());

        assertEquals(0, requests.get(), "a refused -ct must send nothing: " + requestLog);
        assertNull(startBody.get(), "a refused run must start no check");
    }


    /**
     * Fix #217. The old assertion pinned {@code "-rd / --reference-data is not supported"}; it is
     * <b>inverted</b> here rather than reworded, because any rewording that kept "is not supported"
     * would still have passed. {@code -rd} is now translated into a complement
     * {@code datasetFilter}: the reference members are uploaded and everything <i>not</i> named by
     * {@code -rd} is validated.
     */
    @Test
    void referenceDataIsTranslatedIntoAComplementDatasetFilter(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv", "ae.csv");
        Path ref = studyDirNamed(tmp, "refdir", "vs.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-rd",
                ref.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code());
        assertFalse(res.err().contains("is not supported"),
                "-rd must no longer be reported as unsupported: " + res.err());
        assertTrue(res.err().contains("translated into a datasetFilter complement"), res.err());
        // 2 study files + the reference member.
        assertEquals(3, uploads.get(), "the -rd member must be uploaded into the session");
        // The filter names the study members only; VS is absent, so it becomes a ReferenceDataset
        // server-side — visible to cross-dataset rules, never validated.
        assertTrue(startBody.get().contains("\"datasetFilter\":[\"ae.csv\",\"dm.csv\"]"),
                startBody.get());
        assertFalse(startBody.get().contains("vs.csv"), startBody.get());
        // The REST referenceDataFilenames field is deliberately NOT sent: naming a file there
        // resolves it inside the one flat data library and opens it as a *library*, which kills
        // the run for Dataset-JSON / CSV / Parquet.
        assertFalse(startBody.get().contains("referenceDataFilenames"), startBody.get());
    }


    /**
     * The central correctness question of Fix #217: {@code -ds} and {@code -rd} are not independent
     * lists. The filter is <b>{@code -ds} MINUS {@code -rd}</b> — a dataset named by both is a
     * reference, because letting {@code -ds} win would validate a reference dataset.
     */
    @Test
    void datasetFilterIsDatasetMinusReferenceData(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "adsl.csv", "adae.csv");
        Path ref = studyDirNamed(tmp, "refdir", "dm.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-ds",
                "ADSL,ADAE,DM", "-rd", ref.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code());
        // DM was named by BOTH -ds and -rd; -rd wins, so DM is dropped from the filter.
        assertTrue(startBody.get().contains("\"datasetFilter\":[\"ADSL\",\"ADAE\"]"),
                startBody.get());
    }


    /**
     * The subtraction is by the engine's comparison key (extension stripped, upper-cased), not by
     * raw string equality — otherwise {@code -ds dm} against {@code -rd .../dm.csv} would leave DM
     * a validation target.
     */
    @Test
    void referenceSubtractionIgnoresExtensionAndCase(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "adsl.csv");
        Path ref = studyDirNamed(tmp, "refdir", "DM.XPT");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-ds",
                "adsl.csv,dm", "-rd", ref.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code());
        assertTrue(startBody.get().contains("\"datasetFilter\":[\"adsl.csv\"]"), startBody.get());
    }


    /**
     * An empty {@code datasetFilter} means "validate everything" server-side, so a complement that
     * subtracts everything must abort rather than be sent — sending {@code []} would validate the
     * reference data, the exact failure {@code -rd} exists to prevent.
     */
    @Test
    void referenceDataCoveringEveryTargetAbortsRatherThanSendingAnEmptyFilter(@TempDir Path tmp)
        throws Exception
    {
        // Reachable only through -ds: the derived branch subtracts reference members, but a
        // reference member colliding with a study member is dropped from the reference set
        // (targets win), so a -d-derived filter can never empty itself. Here -ds names only VS,
        // which lives solely in the reference library, so the complement is genuinely empty.
        Path data = studyDir(tmp, "dm.csv");
        Path ref = studyDirNamed(tmp, "refdir", "vs.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-ds", "VS",
                "-rd", ref.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(2, res.code());
        assertTrue(res.err().contains("leaving no validation targets"), res.err());
        assertEquals(0, uploads.get(), "the -rd guard must trip before any upload");
        assertNull(startBody.get(), "no check may be started with an empty complement");
    }


    /**
     * A reference member whose name collides with a study member is dropped rather than uploaded —
     * mirroring the engine's "domain already loaded from primary library" skip, and avoiding a
     * flat-namespace upload conflict.
     */
    @Test
    void referenceMemberCollidingWithAStudyMemberIsSkipped(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv", "ae.csv");
        Path ref = studyDirNamed(tmp, "refdir", "dm.xpt", "vs.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-rd",
                ref.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code());
        assertTrue(res.err().contains("reference dataset dm.xpt skipped"), res.err());
        // 2 study files + VS only; the colliding DM is not uploaded.
        assertEquals(3, uploads.get());
        // DM stays a target — it came from the study library, and targets win over references.
        assertTrue(startBody.get().contains("\"datasetFilter\":[\"ae.csv\",\"dm.csv\"]"),
                startBody.get());
    }


    @Test
    void referenceDataPathNotFoundAbortsBeforeAnyUpload(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-rd",
                tmp.resolve("no-such-dir").toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(2, res.code());
        assertTrue(res.err().contains("reference data path not found"), res.err());
        assertEquals(0, uploads.get());
    }


    /**
     * {@code -rd} pointing straight at a define.xml is rejected remotely: uploads are staged flat
     * and the define's href closure is never resolved, so the referenced datasets would never
     * arrive and the reference library would be silently empty.
     */
    @Test
    void referenceDataNamingADefineXmlFileDirectlyIsRejected(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        Path define = tmp.resolve("define.xml");
        Files.writeString(define, "<ODM/>");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-rd",
                define.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(2, res.code());
        assertTrue(res.err().contains("names a define.xml file directly"), res.err());
        assertEquals(0, uploads.get());
    }


    /** A define.xml inside a reference directory is skipped — it would collide with the study's. */
    @Test
    void referenceDirectoryDefineXmlIsSkippedNotUploaded(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "adsl.csv");
        Path ref = studyDirNamed(tmp, "refdir", "dm.csv");
        Files.writeString(ref.resolve("define.xml"), "<ODM/>");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-rd",
                ref.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code());
        assertTrue(res.err().contains("is not uploaded in --remote mode"), res.err());
        // 1 study file + dm.csv; the reference define.xml is not uploaded.
        assertEquals(2, uploads.get());
    }


    /**
     * Without {@code -d} and without {@code -ds} there is nothing to derive a positive filter from,
     * so the translation is refused instead of silently validating the reference data. Reached
     * through the legacy {@code -dxp}-as-data-library fallback: {@code Args.parse} requires one of
     * {@code -d} / {@code -dxp} (<i>"One of --data or --define-xml-path is required"</i>), so a
     * {@code -dxp}-only run is the only way into this branch.
     */
    @Test
    void referenceDataWithoutDataOrDatasetFilterIsRefused(@TempDir Path tmp) throws Exception
    {
        Path ref = studyDirNamed(tmp, "refdir", "dm.csv");
        Path define = tmp.resolve("define.xml");
        Files.writeString(define, "<ODM/>");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-dxp", define.toString(), "-rd",
                ref.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(2, res.code());
        assertTrue(res.err().contains("needs -d / --data"), res.err());
        assertEquals(0, uploads.get());
    }


    /**
     * The mirror of the empty-complement guard: when {@code -rd} names a domain the study library
     * <i>also</i> supplies, the study copy stays a validation target. This matches local mode
     * exactly — {@code loadReferenceLibrary} skips a reference domain that is "already loaded from
     * primary library" — so the reference member is dropped from the subtraction rather than
     * knocking the study's own dataset out of the filter.
     */
    @Test
    void aStudyMemberNamedByBothDatasetAndReferenceDataStaysATarget(@TempDir Path tmp)
        throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        Path ref = studyDirNamed(tmp, "refdir", "dm.xpt");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-ds", "DM",
                "-rd", ref.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code());
        assertTrue(res.err().contains("reference dataset dm.xpt skipped"), res.err());
        assertEquals(1, uploads.get(), "the colliding reference member must not be uploaded");
        assertTrue(startBody.get().contains("\"datasetFilter\":[\"DM\"]"), startBody.get());
    }


    /**
     * A {@code -d} that does not resolve must read as a bad path, not as *"the -rd translation
     * needs -d"* — the translation guard would otherwise swallow a plain typo, because a missing
     * directory enumerates to zero study members.
     */
    @Test
    void referenceDataWithAMissingDataPathReportsThePathNotTheTranslation(@TempDir Path tmp)
        throws Exception
    {
        Path ref = studyDirNamed(tmp, "refdir", "dm.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d",
                tmp.resolve("not-there").toString(), "-rd", ref.toString(), "-o",
                tmp.resolve("o.json").toString());

        assertEquals(2, res.code());
        assertTrue(res.err().contains("data path not found"), res.err());
        assertFalse(res.err().contains("needs -d / --data"), res.err());
        assertEquals(0, uploads.get());
    }


    /** A single-file {@code -d} derives a one-entry filter naming that file. */
    @Test
    void singleFileDataWithReferenceDataDerivesThatOneMember(@TempDir Path tmp) throws Exception
    {
        Path single = tmp.resolve("adsl.csv");
        Files.writeString(single, "STUDYID,USUBJID\n1,1\n");
        Path ref = studyDirNamed(tmp, "refdir", "dm.csv");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", single.toString(), "-rd",
                ref.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code());
        assertEquals(2, uploads.get());
        assertTrue(startBody.get().contains("\"datasetFilter\":[\"adsl.csv\"]"), startBody.get());
    }


    /** A single-file {@code -rd} (not a directory) uploads that one file as a reference member. */
    @Test
    void singleFileReferenceDataUploadsAndIsExcludedFromTheFilter(@TempDir Path tmp)
        throws Exception
    {
        Path data = studyDir(tmp, "adsl.csv");
        Path refFile = tmp.resolve("dm.csv");
        Files.writeString(refFile, "STUDYID,USUBJID\n1,1\n");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-rd",
                refFile.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code());
        assertEquals(2, uploads.get());
        assertTrue(startBody.get().contains("\"datasetFilter\":[\"adsl.csv\"]"), startBody.get());
    }


    /** Without {@code -rd}, {@code -ds} is still sent verbatim — the merge must not disturb it. */
    @Test
    void datasetFilterWithoutReferenceDataIsUnchanged(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv", "ae.csv");

        int code = run("--remote", baseUrl(), "-d", data.toString(), "-ds", "DM", "-o",
                tmp.resolve("o.json").toString());

        assertEquals(0, code);
        assertTrue(startBody.get().contains("\"datasetFilter\":[\"DM\"]"), startBody.get());
    }


    /**
     * Without {@code -ds} and without {@code -rd} no filter is sent at all (every member a target).
     */
    @Test
    void noDatasetFilterKeyWhenNeitherDatasetNorReferenceDataGiven(@TempDir Path tmp)
        throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");

        int code = run("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("o.json").toString());

        assertEquals(0, code);
        assertFalse(startBody.get().contains("datasetFilter"), startBody.get());
    }


    /**
     * PLAN-report-conformance-fields review round 2 L1: every {@code --rules-file} is uploaded and
     * named in {@code rulesFilenames}, and the server loads each one — so the former Note claiming
     * that only the first is uploaded was false and is gone.
     */
    @Test
    void multipleRulesFilesAreAllUploadedAndNamed(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        Path r1 = tmp.resolve("r1.json");
        Path r2 = tmp.resolve("r2.json");
        Files.writeString(r1, "{}");
        Files.writeString(r2, "{}");

        // -mp satisfies the V4 parse-time guard (rules files without a package need -mp);
        // in remote mode the token is forwarded verbatim, never resolved locally.
        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--rules-file", r1.toString(), "--rules-file", r2.toString(), "-mp", "sdtmig/3-4",
                "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code());
        assertTrue(startBody.get().contains("\"rulesFilenames\":[\"r1.json\",\"r2.json\"]"),
                startBody.get());
        assertFalse(res.err().contains("--rules-file"),
                "no Note may claim that only one --rules-file is uploaded: " + res.err());
    }


    @Test
    void defineXmlMissingAbortsBeforeStartCheck(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        Path missingDefine = tmp.resolve("define.xml");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-dxp",
                missingDefine.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(2, res.code());
        assertTrue(res.err().contains("define.xml not found"), res.err());
        assertNull(startBody.get(), "a missing define.xml must abort before startCheck");
    }


    @Test
    void rulesFileMissingAbortsBeforeStartCheck(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        Path missingRules = tmp.resolve("rules.json");

        // -mp satisfies the V4 parse-time guard so the missing-file check is what fires.
        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(),
                "--rules-file", missingRules.toString(), "-mp", "sdtmig/3-4", "-o",
                tmp.resolve("o.json").toString());

        assertEquals(2, res.code());
        assertTrue(res.err().contains("rules file not found"), res.err());
        assertNull(startBody.get(), "a missing rules file must abort before startCheck");
    }


    @Test
    void singleFileDataUploadsExactlyOnce(@TempDir Path tmp) throws Exception
    {
        // -d pointing at a single file (not a directory) takes the else-branch of uploadData.
        Path single = tmp.resolve("dm.csv");
        Files.writeString(single, "STUDYID,USUBJID\n1,1\n");

        int code = run("--remote", baseUrl(), "-d", single.toString(), "-o",
                tmp.resolve("o.json").toString());

        assertEquals(0, code);
        assertEquals(1, uploads.get(), "a single data file must upload exactly once");
    }


    @Test
    void definePresentIsUploadedAndReferencedInRequest(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        Path define = tmp.resolve("define.xml");
        Files.writeString(define, "<ODM/>");

        int code = run("--remote", baseUrl(), "-d", data.toString(), "-dxp", define.toString(),
                "-o", tmp.resolve("o.json").toString());

        assertEquals(0, code);
        // 1 data file + 1 define.xml.
        assertEquals(2, uploads.get());
        assertTrue(startBody.get().contains("\"defineXmlFilename\":\"define.xml\""),
                startBody.get());
    }


    @Test
    void remoteUrlResolvedFromSystemProperty(@TempDir Path tmp) throws Exception
    {
        System.setProperty(RemoteConfig.PROP_URL, baseUrl());
        Path data = studyDir(tmp, "dm.csv");
        Path out = tmp.resolve("report.json");

        int code = run("-d", data.toString(), "-o", out.toString());

        assertEquals(0, code);
        assertTrue(Files.exists(out));
    }

    // ------------------------------------------------------------------
    // FL-a: notes, progress, interrupt / transport failure, the -d-less run, sub-directories,
    // an unparseable define path and a report that is not JSON
    // ------------------------------------------------------------------


    /**
     * The {@code -ca} note ({@code -ct} is forwarded since RS1c): none without {@code -ca}, and
     * {@code -ca} trips it, naming only {@code -ca}.
     */
    @Test
    void theCaNoteAppearsForCa_andNotWithout(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        RunResult plain = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("plain.json").toString());
        assertEquals(0, plain.code(), plain.err());
        assertFalse(plain.err().contains("server-side configuration in --remote mode and is"),
                plain.err());

        RunResult caOnly = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-ca",
                tmp.resolve("store.zip").toString(), "-o", tmp.resolve("ca.json").toString());
        assertEquals(0, caOnly.code(), caOnly.err());
        assertTrue(caOnly.err().contains("Note: -ca is server-side configuration in --remote mode"
                + " and is ignored by the client."), caOnly.err());
        assertFalse(caOnly.err().contains("-ct"), caOnly.err());
    }


    /** Each non-terminal poll logs one progress line; the terminal status logs none. */
    @Test
    void progressIsLoggedForEveryNonTerminalPollOnly(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        statusSequence.add("QUEUED");
        statusSequence.add("RUNNING");
        List<String> progress = new java.util.ArrayList<>();
        RunResult res;
        try (LoggerCapture log = LoggerCapture.attach(CdiscValidate.class.getName()))
        {
            res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                    tmp.resolve("o.json").toString());
            infoLines(log).stream().filter(l -> l.contains("remote status="))
                    .forEach(progress::add);
        }
        assertEquals(0, res.code(), res.err());
        assertEquals(List.of("  remote status=QUEUED rulesExecuted=5",
                "  remote status=RUNNING rulesExecuted=5"), progress);
    }


    /**
     * An interrupted remote run ends with exit 2 and a message, and the thread's interrupt status
     * is restored for the caller. The interrupt is set before the run, so it fires at the client's
     * first HTTP call (session creation) — nothing is uploaded and no check is started.
     */
    @Test
    void anInterruptedRunExitsTwo_andRestoresTheInterruptStatus(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        RunResult res;
        boolean stillInterrupted;
        Thread.currentThread().interrupt();
        try
        {
            res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                    tmp.resolve("o.json").toString());
        }
        finally
        {
            stillInterrupted = Thread.interrupted();
        }
        assertEquals(2, res.code(), res.err());
        assertTrue(res.err().contains("Error: remote validation interrupted."), res.err());
        assertTrue(stillInterrupted, "the interrupt status must be restored, not swallowed");
        assertNull(startBody.get(), "no check may be started");
        assertEquals(0, uploads.get(), "nothing may be uploaded");
    }


    /** A server that cannot be reached is a transport failure: exit 2 and a message saying so. */
    @Test
    void anUnreachableServerIsReportedAsARemoteFailure(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        int closedPort;
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0))
        {
            closedPort = probe.getLocalPort();
        }

        RunResult res = runCapturingErr("--remote", "http://localhost:" + closedPort, "-d",
                data.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(2, res.code(), res.err());
        assertTrue(res.err().contains("Error: remote validation failed: "), res.err());
    }


    /** A {@code -dxp}-only run uploads the define alone; no {@code -d} is not a failed upload. */
    @Test
    void aDefineOnlyRunUploadsTheDefineAndStartsTheCheck(@TempDir Path tmp) throws Exception
    {
        Path define = tmp.resolve("define.xml");
        Files.writeString(define, "<ODM/>");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-dxp", define.toString(), "-o",
                tmp.resolve("o.json").toString());

        assertEquals(0, res.code(), res.err());
        assertEquals(1, uploads.get(), "only the define.xml is uploaded");
        assertTrue(startBody.get().contains("\"defineXmlFilename\":\"define.xml\""),
                startBody.get());
    }


    /** Without {@code -dxp} the request names no define file at all — not even an empty one. */
    @Test
    void noDefineXmlFilenameKeyWithoutADefine(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");

        assertEquals(0, run("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("o.json").toString()));
        assertFalse(startBody.get().contains("defineXmlFilename"), startBody.get());
    }


    /**
     * Sub-directories of {@code -d} and of an {@code -rd} directory are neither uploaded nor named
     * as validation targets: only regular files are members.
     */
    @Test
    void subdirectoriesAreNeitherUploadedNorNamedAsTargets(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        Files.createDirectory(data.resolve("nested"));
        Path ref = studyDirNamed(tmp, "refdir", "vs.csv");
        Files.createDirectory(ref.resolve("archive"));

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-rd",
                ref.toString(), "-o", tmp.resolve("o.json").toString());

        assertEquals(0, res.code(), res.err());
        assertEquals(2, uploads.get(), "dm.csv and the reference vs.csv, no directory");
        assertTrue(startBody.get().contains("\"datasetFilter\":[\"dm.csv\"]"), startBody.get());
        assertFalse(startBody.get().contains("nested"), startBody.get());

        uploads.set(0);
        assertEquals(0, run("--remote", baseUrl(), "-d", data.toString(), "-o",
                tmp.resolve("o2.json").toString()));
        assertEquals(1, uploads.get(), "without -rd too, only the regular file is uploaded");
    }


    /**
     * A define path the platform cannot parse is reported verbatim — the clean not-found message,
     * naming what the user typed.
     */
    @Test
    void anUnparseableDefinePathIsReportedVerbatim(@TempDir Path tmp) throws Exception
    {
        Path data = studyDir(tmp, "dm.csv");
        String unparseable = tmp.resolve("define").toString() + "\0.xml";

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-dxp",
                unparseable, "-o", tmp.resolve("o.json").toString());

        assertEquals(2, res.code(), res.err());
        assertTrue(res.err().contains("Error: define.xml not found: " + unparseable), res.err());
        assertNull(startBody.get(), "an unusable define path must abort before startCheck");
    }


    /** A report body that is not JSON is still written, and fabricates no run-level note. */
    @Test
    void aNonJsonReportIsWrittenAndPrintsNoNote(@TempDir Path tmp) throws Exception
    {
        reportBody = "not a JSON report";
        Path data = studyDir(tmp, "dm.csv");
        Path out = tmp.resolve("o.json");

        RunResult res = runCapturingErr("--remote", baseUrl(), "-d", data.toString(), "-o",
                out.toString());

        assertEquals(0, res.code(), res.err());
        assertEquals("not a JSON report", Files.readString(out));
        assertFalse(res.err().contains("Dictionary basis:"), res.err());
        assertFalse(res.err().contains("CT selection:"), res.err());
    }

    /** Stub of the corej REST endpoints the client drives. */
    private final class StubHandler implements HttpHandler
    {

        @Override
        public void handle(HttpExchange ex) throws IOException
        {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (auth != null)
            {
                authHeaders.add(auth);
            }
            byte[] reqBody = ex.getRequestBody().readAllBytes();
            requests.incrementAndGet();
            requestLog.add(method + " " + path);

            if ("GET".equals(method) && "/api/info".equals(path))
            {
                infoRequests.incrementAndGet();
                respond(ex, infoStatus, infoBody);
            }
            else if ("POST".equals(method) && "/api/sessions".equals(path))
            {
                respond(ex, 201, "{\"sessionId\":\"s1\"}");
            }
            else if ("POST".equals(method) && path.endsWith("/files"))
            {
                uploads.incrementAndGet();
                respond(ex, 201, "{\"sessionId\":\"s1\",\"filename\":\"f\",\"size\":1}");
            }
            else if ("POST".equals(method) && path.endsWith("/checks"))
            {
                startBody.set(new String(reqBody, StandardCharsets.UTF_8));
                respond(ex, 201, "{\"checkRunId\":\"r1\"}");
            }
            else if ("GET".equals(method) && path.endsWith("/status"))
            {
                String status = statusSequence.poll();
                respond(ex, 200,
                        "{\"status\":\"" + (status != null ? status : runStatus)
                                + "\",\"findingCount\":2,\"rulesExecuted\":5,\"message\":\""
                                + statusMessage + "\"" + (statusFailureKind == null ? ""
                                        : ",\"failureKind\":\"" + statusFailureKind + "\"")
                                + "}");
            }
            else if ("GET".equals(method) && path.endsWith("/report-v2"))
            {
                respond(ex, 200, REPORT_V2);
            }
            else if ("GET".equals(method) && path.endsWith("/report"))
            {
                respond(ex, 200, reportBody);
            }
            else
            {
                respond(ex, 404, "{}");
            }
        }


        private void respond(HttpExchange ex, int code, String body) throws IOException
        {
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(code, b.length);
            try (OutputStream os = ex.getResponseBody())
            {
                os.write(b);
            }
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
