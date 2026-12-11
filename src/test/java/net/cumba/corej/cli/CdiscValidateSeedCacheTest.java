package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import net.cumba.cdisc.metadata.store.CodetableEdition;
import net.cumba.cdisc.metadata.store.CodetableFixtures;
import net.cumba.cdisc.metadata.store.CodetableState;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.MetadataStoreFixtures;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.ReferenceListState;
import net.cumba.cdisc.metadata.store.StoredCodetables;
import net.cumba.cdisc.metadata.store.StoredReferenceLists;
import net.cumba.cdisc.metadata.store.seed.codetable.CodetableFolderReader;
import net.cumba.cdisc.metadata.store.seed.codetable.CodetableWorkbooks;
import net.razorvine.pickle.Pickler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end coverage of the CLI's {@code --seed-cache} maintenance mode — since cache 8b-1 the
 * rebuild of the <b>unified metadata store</b> (one zip) rather than the retired web-api cache
 * directory.
 *
 * <p>
 * These drive {@code CdiscValidate.run(String[], PrintStream, PrintStream)} — the same entry point
 * {@code main} uses — so option wiring, mutual exclusion, target resolution and exit codes are all
 * exercised together. Seeding runs from a local pickle directory, so no network is involved.
 * </p>
 */
@org.junit.jupiter.api.extension.ExtendWith(WorkingDirectoryStaysCleanExtension.class)
@org.junit.jupiter.api.extension.ExtendWith(HomeStaysCleanExtension.class)
class CdiscValidateSeedCacheTest
{

    /** An errata register digest no build ships: the store was corrected under another one. */
    private static final String OTHER_ERRATA = "sha256:"
            + "0000000000000000000000000000000000000000000000000000000000000000";

    private record Run(int exitCode, String out, String err)
    {
    }

    private static Run invoke(String... aArgs) throws Exception
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code;
        try (PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
                PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8))
        {
            code = OfflineCli.run(aArgs, o, e);
        }
        return new Run(code, out.toString(StandardCharsets.UTF_8),
                err.toString(StandardCharsets.UTF_8));
    }


    /** A minimal but realistic pickle cache: one standards entry and one CT package. */
    static Path pickleDir(Path aRoot) throws IOException
    {
        Path dir = Files.createDirectories(aRoot.resolve("pkl"));

        Map<String, Object> self = new LinkedHashMap<>();
        self.put("href", "/mdr/sdtmig/3-4");
        Map<String, Object> links = new LinkedHashMap<>();
        links.put("self", self);
        Map<String, Object> ig = new LinkedHashMap<>();
        ig.put("_links", links);
        ig.put("name", "SDTMIG");
        Map<String, Object> standards = new LinkedHashMap<>();
        standards.put("standards/sdtmig/3-4", ig);
        Files.write(dir.resolve("standards_details.pkl"), new Pickler().dumps(standards));

        Map<String, Object> ct = new LinkedHashMap<>();
        ct.put("package", "sdtmct-2024-09-27");
        ct.put("codelists", List.of());
        Files.write(dir.resolve("sdtmct-2024-09-27.pkl"), new Pickler().dumps(ct));
        return dir;
    }


    @Test
    void seedsFromALocalDirectoryIntoTheGivenStoreFile(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());

        assertEquals(0, run.exitCode(), run.err());
        // F-cli-05: the summary reaches the OPERATOR's stream, not only the logger. Until now a
        // seeding step said nothing on stderr whatever it did or failed to do.
        assertTrue(run.err().contains("Metadata store seeded at " + store + ":"), run.err());
        // ⚠ The load-bearing check: the written file must open through the ENGINE's own reader —
        // a store the seeder "wrote" but the reader rejects is silently inert.
        try (MetadataStore opened = MetadataStore.open(store))
        {
            assertEquals(List.of("sdtmct-2024-09-27"), opened.publishedCtPackages());
            assertTrue(opened.product("standards/sdtmig/3-4").isPresent(),
                    "the projected IG product must be readable");
        }
    }


    /** A codetables folder holding one synthetic DD-shaped mapping file (no CDISC content). */
    static Path codetablesDir(Path aRoot) throws IOException
    {
        Path dir = Files.createDirectories(aRoot.resolve("codetables"));
        CodetableWorkbooks.ddShaped().write(dir.resolve("DD_Codetable_Mapping_2023-06-30.xlsx"));
        Files.writeString(dir.resolve("notes.txt"), "not a codetable");
        // a workbook whose name is no mapping file: reported, never opened (CD-1, owner 2026-11-05)
        Files.writeString(dir.resolve("Codes.xlsx"), "not a workbook");
        return dir;
    }


    static StoredCodetables codetablesOf(Path aStore) throws IOException
    {
        try (MetadataStore opened = MetadataStore.open(aStore))
        {
            return opened.codetables();
        }
    }


    /**
     * G-350 (ENG-D21): {@code --codetables-dir} on a seed run reads the folder into the store's
     * codetables part, and the seed's {@code codetables:} lines reach the operator's stream — the
     * editions read and the file it ignored.
     */
    @Test
    void aCodetablesFolderIsSeededIntoTheStoreAndReported(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");
        Path folder = codetablesDir(root);

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString(), "--codetables-dir", folder.toString());

        assertEquals(0, run.exitCode(), run.err());
        StoredCodetables codetables = codetablesOf(store);
        assertEquals(CodetableState.SEEDED, codetables.state());
        assertEquals(List.of("DD"), ((StoredCodetables.Seeded) codetables).editions().stream()
                .map(CodetableEdition::id).toList());
        assertTrue(run.err().contains("  codetables: read 1 editions from "
                + folder.toAbsolutePath() + ": DD@2023-06-30"), run.err());
        assertTrue(
                run.err().contains(
                        "  codetables: not a codetable mapping file, ignored: " + "Codes.xlsx"),
                run.err());
        // CD-1 (a): a file that is no workbook at all is not considered, so not reported
        assertFalse(run.err().contains("notes.txt"), run.err());
    }


    /**
     * ENG-D21's carry-forward arm: a re-seed WITHOUT a folder keeps the existing store's codetables
     * and says so; {@code --seed-overwrite} without a folder drops them and says so.
     */
    @Test
    void withoutAFolderTheCodetablesAreCarriedAndOverwriteDropsThem(@TempDir Path root)
        throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");
        Path pickles = pickleDir(root);
        assertEquals(0, invoke("--seed-cache-from-dir", pickles.toString(), "-ca", store.toString(),
                "--codetables-dir", codetablesDir(root).toString()).exitCode());

        Run carried = invoke("--seed-cache-from-dir", pickles.toString(), "-ca", store.toString());
        assertEquals(0, carried.exitCode(), carried.err());
        assertEquals(CodetableState.SEEDED, codetablesOf(store).state());
        assertTrue(carried.err().contains("  codetables: no codetables folder given - carried "
                + "forward from the existing store (1 editions"), carried.err());

        Run dropped = invoke("--seed-cache-from-dir", pickles.toString(), "-ca", store.toString(),
                "--seed-overwrite");
        assertEquals(0, dropped.exitCode(), dropped.err());
        assertEquals(CodetableState.NOT_SEEDED, codetablesOf(store).state());
        assertTrue(dropped.err().contains("  codetables: refresh without a codetables folder"),
                dropped.err());
    }


    /**
     * PLAN-feature-store-iso3166-countries ISO-D4 on the CLI: a seed over a store whose
     * reference-lists part carries a list this build does not know keeps that list, and the seed
     * report's {@code reference lists:} line reaches the operator's stream. The CLI publishes a
     * staged seed and re-targets its report to the real store; that copy must keep the report's
     * reference-list lines (it went through the constructor without them, so the line vanished).
     */
    @Test
    void aCarriedReferenceListIsReportedOnTheOperatorsStream(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");
        StoredReferenceLists.Entry later = new StoredReferenceLists.Entry("XTEST-LIST",
                "a later list", "code", "ed-1", "a later build's source", "CC0-1.0",
                List.of("A1", "B2"));
        new MetadataStoreWriter().publishedCtPackages(List.of()).productCatalogue(List.of())
                .referenceLists(StoredReferenceLists.seeded(List.of(later))).write(store);

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());

        assertEquals(0, run.exitCode(), run.err());
        try (MetadataStore opened = MetadataStore.open(store))
        {
            StoredReferenceLists lists = opened.referenceLists();
            assertEquals(ReferenceListState.SEEDED, lists.state());
            assertEquals(249, lists.codes(StoredReferenceLists.ISO3166_1_ALPHA3).size());
            assertTrue(lists.entry("XTEST-LIST").isPresent(), "the unknown list is carried");
        }
        assertTrue(run.err().contains("  detail: reference lists: carried forward from the existing"
                + " store, unknown to this build: XTEST-LIST@ed-1"), run.err());
    }


    /**
     * The dry run reads the folder exactly as a real run would (the temporary target it seeds must
     * carry the folder), and still writes nothing.
     */
    @Test
    void aDryRunReadsTheCodetablesFolderToo(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString(), "--codetables-dir", codetablesDir(root).toString(),
                "--seed-dry-run");

        assertEquals(0, run.exitCode(), run.err());
        assertFalse(Files.exists(store), "a dry run must not create the store");
        assertTrue(run.err().contains("  codetables: read 1 editions from "), run.err());
    }


    /** A named folder that is not a directory fails the seed, naming it — never a silent carry. */
    @Test
    void aMissingCodetablesFolderFailsTheSeedNamingIt(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");
        Path missing = root.resolve("no-such-codetables");

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString(), "--codetables-dir", missing.toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("Error: metadata store seeding failed: ")
                && run.err().contains(missing.toAbsolutePath().toString()), run.err());
        assertFalse(Files.exists(store), "a failed seed writes no store");
    }


    /**
     * The precedence: {@code --codetables-dir} &gt; {@code COREJ_CODETABLES_DIR} &gt;
     * {@code corej.codetablesDir} &gt; none (the {@code --dictionaries-dir} order).
     */
    @Test
    void theCodetablesFolderPrecedenceIsFlagThenEnvironmentThenProperty(@TempDir Path root)
    {
        java.util.function.UnaryOperator<String> env = name -> CdiscValidate.ENV_CODETABLES_DIR
                .equals(name) ? root.resolve("from-env").toString() : null;
        java.util.function.UnaryOperator<String> noEnv = _ -> null;
        String before = System.getProperty(CdiscValidate.SP_CODETABLES_DIR);
        try
        {
            System.setProperty(CdiscValidate.SP_CODETABLES_DIR,
                    root.resolve("from-property").toString());
            CdiscValidate.Args flagged = CdiscValidate.Args.parse(new String[]
            {
                    "--seed-cache", "--codetables-dir", root.resolve("from-flag").toString()
            });
            CdiscValidate.Args bare = CdiscValidate.Args.parse(new String[]
            {
                    "--seed-cache"
            });
            assertEquals(root.resolve("from-flag").toAbsolutePath(),
                    CdiscValidate.codetablesDir(flagged, env));
            assertEquals(root.resolve("from-env").toAbsolutePath(),
                    CdiscValidate.codetablesDir(bare, env));
            assertEquals(root.resolve("from-property").toAbsolutePath(),
                    CdiscValidate.codetablesDir(bare, noEnv));
            System.clearProperty(CdiscValidate.SP_CODETABLES_DIR);
            assertEquals(null, CdiscValidate.codetablesDir(bare, noEnv),
                    "nothing configured: no folder, so the store's codetables are carried");
        }
        finally
        {
            if (before == null)
            {
                System.clearProperty(CdiscValidate.SP_CODETABLES_DIR);
            }
            else
            {
                System.setProperty(CdiscValidate.SP_CODETABLES_DIR, before);
            }
        }
    }


    /** Outside a seed run {@code --codetables-dir} reads nothing, and the ignore note says so. */
    @Test
    void codetablesDirOnAValidateRunJoinsTheIgnoreNote()
    {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "--codetables-dir", "/tmp/codetables"
        }, new PrintStream(err, true, StandardCharsets.UTF_8));

        assertTrue(
                err.toString(StandardCharsets.UTF_8)
                        .contains("Note: ignoring unsupported options: --codetables-dir"),
                err.toString(StandardCharsets.UTF_8));
    }


    /** Seeding is standalone: it must not demand -d / -dxp, which normal runs require. */
    @Test
    void seedingDoesNotRequireValidationInputs(@TempDir Path root) throws Exception
    {
        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                root.resolve("metadata-cache.zip").toString());

        assertEquals(0, run.exitCode(), run.err());
        assertFalse(run.err().contains("provide -d"), run.err());
    }


    @Test
    void dryRunWritesNothing(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString(), "--seed-dry-run");

        assertEquals(0, run.exitCode(), run.err());
        assertFalse(Files.exists(store), "a dry run must not create the store");
    }


    @Test
    void mutuallyExclusiveSourcesAreAUsageError(@TempDir Path root) throws Exception
    {
        Run run = invoke("--seed-cache", "https://example.org/repo", "--seed-cache-from-dir",
                pickleDir(root).toString(), "-ca", root.resolve("metadata-cache.zip").toString());

        assertEquals(2, run.exitCode());
        assertTrue(run.err().contains("mutually exclusive"), run.err());
    }


    /** The third source is mutually exclusive with each of the other two as well. */
    @Test
    void fromApiBesideFromDirIsAUsageError(@TempDir Path root) throws Exception
    {
        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(),
                "--seed-cache-from-api", "-ca", root.resolve("metadata-cache.zip").toString());

        assertEquals(2, run.exitCode());
        assertTrue(run.err().contains("mutually exclusive"), run.err());
    }


    /**
     * {@code --seed-cache-from-api} without an API key is a usage error naming the keyless
     * alternative — never a silent no-op and never a network attempt.
     */
    @Test
    void fromApiWithoutAnApiKeyIsAUsageErrorNamingTheAlternative(@TempDir Path root)
        throws Exception
    {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                System.getenv("CDISC_API_KEY") == null
                        && System.getProperty("cdisc.library.api.key") == null,
                "a CDISC Library API key is configured — the keyless refusal is untestable");
        Run run = invoke("--seed-cache-from-api", "-ca",
                root.resolve("metadata-cache.zip").toString());

        assertEquals(2, run.exitCode(), run.err());
        assertTrue(run.err().contains("needs a CDISC Library API key"), run.err());
        assertTrue(run.err().contains("--seed-cache"), run.err());
        assertFalse(Files.exists(root.resolve("metadata-cache.zip")), run.err());
    }


    /**
     * PLAN-feature-seed-from-cdisc-api SD-21: an API seed refuses a non-https base URL before the
     * key is sent - exit code 1, as every other seed failure, the store untouched, the key in no
     * output. A fake key; the real environment is only asked whether it would override the test.
     */
    @Test
    void fromApiWithAnHttpBaseUrlFailsWithExitCodeOneAndSendsNothing(@TempDir Path root)
        throws Exception
    {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                System.getenv("CDISC_API_KEY") == null && System.getenv("CDISC_API_URL") == null,
                "the environment's key or URL would override the test's");
        String fake = "fake-key-for-tests-only";
        String savedKey = System.getProperty("cdisc.library.api.key");
        String savedUrl = System.getProperty("cdisc.library.api.url");
        System.setProperty("cdisc.library.api.key", fake);
        System.setProperty("cdisc.library.api.url", "http://127.0.0.1:1/api/");
        try
        {
            Run run = invoke("--seed-cache-from-api", "-ca",
                    root.resolve("metadata-cache.zip").toString());

            assertEquals(1, run.exitCode(), run.err());
            assertTrue(run.err().contains("metadata store seeding failed"), run.err());
            assertTrue(run.err().contains("is not https"), run.err());
            assertFalse((run.out() + run.err()).contains(fake), "the key is never printed");
            assertFalse(Files.exists(root.resolve("metadata-cache.zip")), run.err());
        }
        finally
        {
            restoreProperty("cdisc.library.api.key", savedKey);
            restoreProperty("cdisc.library.api.url", savedUrl);
        }
    }


    /**
     * T2 review H1 of PLAN-feature-seed-from-cdisc-api: a configured key carrying an invisible
     * character (U+200B, U+FEFF) is refused before any request - exit code 1, the refusal named,
     * the key in no output, no store. Before, the JDK's HTTP client refused the header with the
     * whole key in its message, which this command printed. The https base URL points at a port
     * nothing listens on, so a request that was made would fail differently. Fake keys only; the
     * real environment is only asked whether it would override the test.
     */
    @Test
    void fromApiWithAnInvisibleCharacterInTheKeyIsRefusedWithoutPrintingIt(@TempDir Path root)
        throws Exception
    {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                System.getenv("CDISC_API_KEY") == null && System.getenv("CDISC_API_URL") == null,
                "the environment's key or URL would override the test's");
        String savedKey = System.getProperty("cdisc.library.api.key");
        String savedUrl = System.getProperty("cdisc.library.api.url");
        System.setProperty("cdisc.library.api.url", "https://127.0.0.1:1/api/");
        try
        {
            for (String key : new String[]
            {
                    "SENTINEL-HEAD\u200BSENTINEL-TAIL", "\uFEFFSENTINEL-HEAD-SENTINEL-TAIL"
            })
            {
                System.setProperty("cdisc.library.api.key", key);
                Run run = invoke("--seed-cache-from-api", "-ca",
                        root.resolve("metadata-cache.zip").toString());

                assertEquals(1, run.exitCode(), run.err());
                assertTrue(run.err().contains("metadata store seeding failed"), run.err());
                assertTrue(run.err().contains("visible ASCII"), run.err());
                assertFalse((run.out() + run.err()).contains("SENTINEL"),
                        "the key is never printed");
                assertFalse(Files.exists(root.resolve("metadata-cache.zip")), run.err());
            }
        }
        finally
        {
            restoreProperty("cdisc.library.api.key", savedKey);
            restoreProperty("cdisc.library.api.url", savedUrl);
        }
    }


    private static void restoreProperty(String aName, String aSaved)
    {
        if (aSaved == null)
        {
            System.clearProperty(aName);
        }
        else
        {
            System.setProperty(aName, aSaved);
        }
    }


    @Test
    void aMissingPickleDirectoryFailsWithExitCodeOne(@TempDir Path root) throws Exception
    {
        Run run = invoke("--seed-cache-from-dir", root.resolve("absent").toString(), "-ca",
                root.resolve("metadata-cache.zip").toString());

        assertEquals(1, run.exitCode());
        assertTrue(run.err().contains("metadata store seeding failed"), run.err());
    }


    /**
     * Re-seeding carries forward what the store already holds (plan §5.2: CT packages are immutable
     * once published, presence suffices) and {@code --seed-overwrite} forces a full re-acquisition.
     * Observable through the report's fetched/carried split.
     */
    @Test
    void rerunCarriesInsteadOfRefetchingAndOverwriteForcesReacquisition(@TempDir Path root)
        throws Exception
    {
        Path pkl = pickleDir(root);
        Path store = root.resolve("metadata-cache.zip");
        Run first = invoke("--seed-cache-from-dir", pkl.toString(), "-ca", store.toString());
        assertEquals(0, first.exitCode(), first.err());
        assertTrue(first.err().contains("1 CT packages fetched, 0 carried"), first.err());

        Run reseed = invoke("--seed-cache-from-dir", pkl.toString(), "-ca", store.toString());
        assertEquals(0, reseed.exitCode(), reseed.err());
        assertTrue(reseed.err().contains("0 CT packages fetched, 1 carried"),
                "a re-seed must carry the published package instead of re-reading its pickle: "
                        + reseed.err());

        Run refresh = invoke("--seed-cache-from-dir", pkl.toString(), "-ca", store.toString(),
                "--seed-overwrite");
        assertEquals(0, refresh.exitCode(), refresh.err());
        assertTrue(refresh.err().contains("1 CT packages fetched, 0 carried"),
                "--seed-overwrite must ignore the existing store and re-acquire: " + refresh.err());
    }


    /**
     * F-cli-05. A source that yields no metadata at all used to exit <b>0</b> with an empty summary
     * buried in JUL: a CI pipeline saw a green "seed the store" step followed by a validation run
     * against an empty store. It now follows the {@code --install-dictionaries} template — summary
     * and diagnosis on stderr, and a non-zero exit.
     */
    @Test
    void aSeedThatYieldsNothingFailsAndSaysWhy(@TempDir Path root) throws Exception
    {
        Path empty = Files.createDirectories(root.resolve("no-pickles"));
        // A fresh home: the store's directory does not exist yet.
        Path store = root.resolve("fresh-home").resolve("metadata-cache.zip");

        Run run = invoke("--seed-cache-from-dir", empty.toString(), "-ca", store.toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("Error: the seed source yielded no metadata"), run.err());
        assertTrue(run.err().contains(store.toAbsolutePath().toString()), run.err());
        // The diagnosis says the target "is unchanged": it must be (PACK N N3 follow-up — the
        // seeder used to write an empty ~13 KB store there, and leave its directory behind).
        assertFalse(Files.exists(store), "an empty seed must not create a store: " + run.err());
        assertFalse(Files.exists(store.getParent()),
                "an empty seed must not leave the store's directory behind");
    }


    /**
     * The data-loss arm of the empty-seed contract: {@code --seed-overwrite} ignores the existing
     * store whole, so a seed from a folder that yields nothing used to REPLACE a filled store with
     * an empty one while saying the store "is unchanged". The target keeps its bytes, and no
     * staging file is left beside it.
     */
    @Test
    void anEmptyOverwritingSeedLeavesTheExistingStoreUntouched(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        Run first = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());
        assertEquals(0, first.exitCode(), first.err());
        byte[] before = Files.readAllBytes(store);
        Path empty = Files.createDirectories(root.resolve("no-pickles"));

        Run run = invoke("--seed-cache-from-dir", empty.toString(), "-ca", store.toString(),
                "--seed-overwrite");

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("Error: the seed source yielded no metadata"), run.err());
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(store)),
                "the existing store must keep its bytes: " + run.err());
        try (var listing = Files.list(store.getParent()))
        {
            assertEquals(List.of(store), listing.toList(), "no staging file may be left behind");
        }
    }


    /**
     * A seed that yields metadata publishes it at the target — through a staging file beside it
     * that is moved into place — and the operator's summary names the target, never the staging
     * file.
     */
    @Test
    void aSeedThatYieldsMetadataIsPublishedAtTheTarget(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("fresh-home").resolve("metadata-cache.zip");

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(Files.isRegularFile(store), run.err());
        assertTrue(run.err().contains("-> " + store.toAbsolutePath() + " ("), run.err());
        try (var listing = Files.list(store.getParent()))
        {
            assertEquals(List.of(store), listing.toList(), "no staging file may be left behind");
        }
    }


    /**
     * F-cli-05 / BT-E S-02. A dry run must be worded as a dry run on the operator's stream: the
     * ternary that chooses the wording was previously observable only through the logger, so a
     * mutant that made a dry run report "seeded" survived.
     */
    @Test
    void aDryRunIsWordedAsADryRunOnStderr(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString(), "--seed-dry-run");

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(run.err().contains("Metadata store seeding (dry run) at " + store + ":"),
                run.err());
        assertFalse(run.err().contains("Metadata store seeded at "), run.err());
    }


    /**
     * M4 (review round 1) / D-17: re-seeding over an OLDER-format store is the expected upgrade
     * path, so it must exit 0 with a plain --seed-cache; a NEWER-format store (engine L1) is
     * refused with exit 1 naming --seed-overwrite, and --seed-overwrite then replaces it.
     */
    @Test
    void reseedingAnOldStoreExitsZeroAndANewerStoreIsRefusedUntilOverwrite(@TempDir Path root)
        throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");
        Run first = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());
        assertEquals(0, first.exitCode(), first.err());
        int current;
        try (MetadataStore s = MetadataStore.open(store))
        {
            current = s.manifest().formatVersion();
        }

        relabelFormatVersion(store, 1);
        Run old = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());
        assertEquals(0, old.exitCode(), "an old store re-seeds cleanly: " + old.err());
        assertTrue(!old.err().contains("warning:"), old.err());
        try (MetadataStore s = MetadataStore.open(store))
        {
            assertEquals(current, s.manifest().formatVersion());
        }

        relabelFormatVersion(store, current + 1);
        Run newer = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());
        assertEquals(1, newer.exitCode(), newer.err());
        assertTrue(newer.err().contains("newer build"), newer.err());
        assertTrue(newer.err().contains("--seed-overwrite"), newer.err());

        Run replaced = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString(), "--seed-overwrite");
        assertEquals(0, replaced.exitCode(), replaced.err());
    }


    /**
     * Review REV-C L-2: the engine's refusal to drop a codetables part a NEWER reader wrote is
     * neutral and typed; this surface appends its own options — the codetables folder or
     * {@code --seed-overwrite} — and the folder then governs.
     */
    @Test
    void aNewerReadersCodetablesRefuseASeedNamingThisSurfacesOptions(@TempDir Path root)
        throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");
        // corrected under this build's errata register: its products are carried, so the run
        // with the folder drops none of them (RV-SEEDFIX M2 would refuse it otherwise)
        MetadataStoreFixtures.populatedWriter()
                .codetables(CodetableFixtures.seeded(CodetableFolderReader.REVISION + 1))
                .addProvenance(new net.cumba.cdisc.metadata.store.StoreProvenance("errata-register",
                        net.cumba.cdisc.metadata.store.seed.StoreErrata.shippedDigest(), ""))
                .write(store);

        Run refused = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());

        assertEquals(1, refused.exitCode(), refused.err());
        assertTrue(refused.err().contains("Error: metadata store seeding failed: metadata store "
                + store + " holds codetables of reader revision "
                + (CodetableFolderReader.REVISION + 1) + "; this build reads revision "
                + CodetableFolderReader.REVISION + "; they were written by a newer build. Refusing"
                + " to drop them without an explicit refresh. Pass --codetables-dir to re-seed"
                + " them from the codetables folder, or --seed-overwrite to drop them"
                + " deliberately, or upgrade this tool."), refused.err());
        assertFalse(refused.err().contains("with refresh"), refused.err());

        Run folder = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString(), "--codetables-dir", codetablesDir(root).toString());
        // the folder governs (the fixture baseline publishes a CT package this pickle source
        // lacks, so the run's exit code carries that unrelated warning)
        assertTrue(folder.err().contains("  codetables: read 1 editions from "), folder.err());
        assertFalse(folder.err().contains("Error:"), folder.err());
        assertEquals(CodetableState.SEEDED, codetablesOf(store).state());
    }


    /**
     * Engine L4 (review round 1): a SHORT {@code -mp} key ({@code 3-4}, a bare suffix that needs
     * the catalogue; review round 2 M-MP exempts full-form keys) against an OLD-FORMAT store is
     * refused naming the store's format and this surface's remedy — not "cannot be resolved: no
     * product catalogue", which is what "no store configured" looks like.
     */
    @Test
    void aShortProductKeyAgainstAnOldFormatStoreNamesTheFormatProblem(@TempDir Path root)
        throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");
        Run seeded = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());
        assertEquals(0, seeded.exitCode(), seeded.err());
        relabelFormatVersion(store, 1);
        Path data = Files.createDirectory(root.resolve("data"));

        Run run = invoke("-d", data.toString(), "-mp", "3-4", "-ca", store.toString(), "-o",
                root.resolve("mp.json").toString(), "--rules-dir", root.toString());

        assertEquals(2, run.exitCode(), run.err());
        assertTrue(run.err().contains("is format 1"), run.err());
        assertTrue(run.err().contains("--seed-cache"), run.err());
        assertTrue(!run.err().contains("cannot be resolved"), run.err());
    }


    /** The relabel trick the store tests use: rewrite the manifest's formatVersion in place. */
    static void relabelFormatVersion(Path aStore, int aVersion) throws IOException
    {
        rewriteManifest(aStore, manifest -> manifest.replaceFirst("\"formatVersion\" : \\d+",
                "\"formatVersion\" : " + aVersion));
    }


    /** Rewrites the store's manifest in place (the store's open checks the parts, not it). */
    private static void rewriteManifest(Path aStore, java.util.function.UnaryOperator<String> aEdit)
        throws IOException
    {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(aStore.toFile()))
        {
            Enumeration<? extends ZipEntry> names = zip.entries();
            while (names.hasMoreElements())
            {
                ZipEntry entry = names.nextElement();
                entries.put(entry.getName(), zip.getInputStream(entry).readAllBytes());
            }
        }
        String manifest = new String(entries.get("manifest.json"), StandardCharsets.UTF_8);
        String relabelled = aEdit.apply(manifest);
        assertTrue(!relabelled.equals(manifest), "the rewrite must change the manifest");
        entries.put("manifest.json", relabelled.getBytes(StandardCharsets.UTF_8));
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(aStore)))
        {
            for (Map.Entry<String, byte[]> entry : entries.entrySet())
            {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }


    /**
     * A {@code *ct-*} pickle whose stem the store's id grammar rejects: the seeder excludes it from
     * the store AND its published enumeration, with a warning.
     */
    private static void addCtPackageWithAnInvalidId(Path aPickleDir) throws IOException
    {
        Map<String, Object> ct = new LinkedHashMap<>();
        ct.put("package", "Xct-2024-09-27");
        ct.put("codelists", List.of());
        Files.write(aPickleDir.resolve("Xct-2024-09-27.pkl"), new Pickler().dumps(ct));
    }


    /**
     * C2-02 / F-cli-05, RULED 2026-09-08: <i>"If the seeding was not fully successful (partially is
     * also not fully successful) then fail."</i> A warning here means part of the source was
     * excluded from the store — seeded, but not fully. Onto a FRESH home (no store yet: nothing to
     * lose) the rest IS written, the run still fails, and the warning is on the operator's stream
     * rather than buried in JUL. Over an existing store a partial seed that drops a product is
     * refused instead: {@link #aSeedThatWouldDropSomeProductsIsRefusedAndTheStoreKept}.
     */
    @Test
    void aSeedThatWarnsOntoAFreshHomeFailsEvenThoughTheStoreWasWritten(@TempDir Path root)
        throws Exception
    {
        Path pkl = pickleDir(root);
        addCtPackageWithAnInvalidId(pkl);
        Path store = root.resolve("metadata-cache.zip");

        Run run = invoke("--seed-cache-from-dir", pkl.toString(), "-ca", store.toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("  warning: "), run.err());
        assertTrue(run.err().contains("not a valid CT package id"), run.err());
        // Not a "nothing was seeded" failure: the run wrote the store, minus the warned entry.
        assertFalse(run.err().contains("yielded no metadata"), run.err());
        try (MetadataStore opened = MetadataStore.open(store))
        {
            assertEquals(List.of("sdtmct-2024-09-27"), opened.publishedCtPackages(),
                    "the store is written WITHOUT the excluded id — partial, not failed");
        }
    }


    /**
     * C2-02, the boundaries the warning rule must not swallow: a re-seed that carries everything,
     * and a dry run. Both do exactly what was asked, so both stay 0.
     */
    @Test
    void aCarryEverythingReSeedAndADryRunBothStayZero(@TempDir Path root) throws Exception
    {
        Path pkl = pickleDir(root);
        Path store = root.resolve("metadata-cache.zip");
        assertEquals(0, invoke("--seed-cache-from-dir", pkl.toString(), "-ca", store.toString())
                .exitCode());

        Run reseed = invoke("--seed-cache-from-dir", pkl.toString(), "-ca", store.toString());
        assertEquals(0, reseed.exitCode(), reseed.err());
        assertFalse(reseed.err().contains("  warning: "), reseed.err());

        Run dry = invoke("--seed-cache-from-dir", pkl.toString(), "-ca",
                root.resolve("other.zip").toString(), "--seed-dry-run");
        assertEquals(0, dry.exitCode(), dry.err());
        assertFalse(dry.err().contains("  warning: "), dry.err());
    }

    // ------------------------------------------------------------------
    // FL-a: the archive source's arguments, the per-entry stderr lines, and the "nothing
    // seeded" sum when seeded and carried entries are both present
    // ------------------------------------------------------------------

    /** Records what the CLI asks the archive seam for, and serves a local pickle directory. */
    private static final class RecordingArchives implements CdiscValidate.PickleArchives
    {

        private final List<String> calls = new java.util.ArrayList<>();

        private final Path dir;

        RecordingArchives(Path aDir)
        {
            dir = aDir;
        }


        @Override
        public net.cumba.cdisc.metadata.store.pickle.PickleSource forRepo(String aRepo,
                @org.jspecify.annotations.Nullable String aRef, String aRepoPath,
                @org.jspecify.annotations.Nullable String aArchiveUrlTemplate,
                @org.jspecify.annotations.Nullable Path aWorkDir)
        {
            calls.add(aRepo + " | " + aRef + " | " + aRepoPath + " | " + aArchiveUrlTemplate + " | "
                    + aWorkDir);
            return new net.cumba.cdisc.metadata.store.pickle.LocalPickleSource(dir);
        }
    }

    private static Run invoke(CdiscValidate.PickleArchives aArchives, String... aArgs)
        throws Exception
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code;
        try (PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
                PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8))
        {
            code = CdiscValidate.run(aArgs, o, e, OfflineCli.DENIED, aArchives,
                    net.cumba.cdisc.metadata.store.seed.StoreCodetablesUpdate::update);
        }
        return new Run(code, out.toString(StandardCharsets.UTF_8),
                err.toString(StandardCharsets.UTF_8));
    }


    /**
     * A bare {@code --seed-cache} asks the archive seam for the default repository and pickle path,
     * with no ref, template or work directory; and the source it returns is what gets seeded.
     */
    @Test
    void aBareSeedCacheAsksForTheDefaultRepositoryAndSeedsWhatItServes(@TempDir Path root)
        throws Exception
    {
        RecordingArchives archives = new RecordingArchives(pickleDir(root));
        Path store = root.resolve("metadata-cache.zip");

        Run run = invoke(archives, "-ca", store.toString(), "--seed-cache");

        assertEquals(0, run.exitCode(), run.err());
        assertEquals(List
                .of(net.cumba.cdisc.metadata.store.pickle.HttpArchivePickleSource.DEFAULT_REPO_URI
                        + " | null | "
                        + net.cumba.cdisc.metadata.store.pickle.HttpArchivePickleSource.DEFAULT_REPO_PATH
                        + " | null | null"),
                archives.calls);
        try (MetadataStore opened = MetadataStore.open(store))
        {
            assertEquals(List.of("sdtmct-2024-09-27"), opened.publishedCtPackages());
        }
    }


    /** Every explicit archive option reaches the seam as given. */
    @Test
    void explicitArchiveOptionsReachTheSeamAsGiven(@TempDir Path root) throws Exception
    {
        RecordingArchives archives = new RecordingArchives(pickleDir(root));
        Path work = root.resolve("work");

        Run run = invoke(archives, "--seed-cache", "https://example.org/rules-engine", "--seed-ref",
                "v1.2", "--seed-repo-path", "pkl/cache", "--seed-archive-url-template",
                "https://example.org/{ref}.zip", "--seed-work-dir", work.toString(), "-ca",
                root.resolve("metadata-cache.zip").toString());

        assertEquals(0, run.exitCode(), run.err());
        assertEquals(
                List.of("https://example.org/rules-engine | v1.2 | pkl/cache"
                        + " | https://example.org/{ref}.zip | " + Path.of(work.toString())),
                archives.calls);
    }


    /** A CT package the source fails to deliver is named on its own {@code missing:} line. */
    @Test
    void aPackageTheSourceFailsToDeliverIsNamedAsMissing(@TempDir Path root) throws Exception
    {
        Path pkl = pickleDir(root);
        Files.writeString(pkl.resolve("sdtmct-2024-09-27.pkl"), "no longer a pickle");

        Run run = invoke("--seed-cache-from-dir", pkl.toString(), "-ca",
                root.resolve("metadata-cache.zip").toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("\n  missing: sdtmct-2024-09-27"), run.err());
    }


    /** A label ending in a footnote marker is spelled out on a {@code detail:} line. */
    @Test
    void aFootnotedLabelIsSpelledOutAsADetailLine(@TempDir Path root) throws Exception
    {
        Path pkl = pickleDir(root);
        Map<String, Object> events = new LinkedHashMap<>();
        events.put("name", "Events");
        events.put("label", "Events*");
        events.put("ordinal", "1");
        writeStandards(pkl, "sdtmig/3-4", List.of(events));

        Run run = invoke("--seed-cache-from-dir", pkl.toString(), "-ca",
                root.resolve("metadata-cache.zip").toString());

        assertTrue(run.err().contains("\n  detail: label ends in a footnote marker: "), run.err());
        assertTrue(run.err().contains("'Events*'"), run.err());
    }


    /**
     * One product seeded and one carried is not "nothing seeded" — the sum of the two is what
     * counts, not their difference.
     */
    @Test
    void aSeededAndACarriedProductAreNotNothing(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");
        Path first = Files.createDirectories(root.resolve("first"));
        writeStandards(first, "sdtmig/3-4", List.of());
        assertEquals(0, invoke("--seed-cache-from-dir", first.toString(), "-ca", store.toString())
                .exitCode());

        Path second = Files.createDirectories(root.resolve("second"));
        writeStandards(second, "sdtmig/3-3", List.of());
        Run run = invoke("--seed-cache-from-dir", second.toString(), "-ca", store.toString());

        assertTrue(
                run.err().contains(
                        "seeded 1 products (1 carried), 0 CT packages fetched, 0" + " carried"),
                run.err());
        assertFalse(run.err().contains("yielded no metadata"), run.err());
    }


    /**
     * One CT package fetched and one carried is not "nothing seeded" either — and a re-seed that
     * only adds a package is a clean, zero-exit run.
     */
    @Test
    void aFetchedAndACarriedCtPackageAreNotNothing(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");
        Path pkl = Files.createDirectories(root.resolve("ct-only"));
        writeCtPackage(pkl, "sdtmct-2024-09-27");
        assertEquals(0, invoke("--seed-cache-from-dir", pkl.toString(), "-ca", store.toString())
                .exitCode());

        writeCtPackage(pkl, "sdtmct-2024-12-20");
        Run run = invoke("--seed-cache-from-dir", pkl.toString(), "-ca", store.toString());

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(
                run.err().contains(
                        "seeded 0 products (0 carried), 1 CT packages fetched, 1" + " carried"),
                run.err());
        assertFalse(run.err().contains("yielded no metadata"), run.err());
    }


    /**
     * RV-CLI-SEED H1: a filled store whose products were corrected under ANOTHER errata register
     * cannot carry them, and every CT package is carried regardless; a source that offers no
     * product used to publish a CT-only store, dropping every product, with exit 0. The seed is
     * refused instead (exit 1, naming the real target and why), the store keeps its bytes and no
     * staging file is left — also under {@code --seed-overwrite} with a CT-only source.
     */
    @Test
    void aSeedThatWouldDropEveryProductIsRefusedAndTheStoreKept(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        assertEquals(0,
                invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca", store.toString())
                        .exitCode());
        relabelErrataRegister(store, OTHER_ERRATA);
        byte[] before = Files.readAllBytes(store);
        Path empty = Files.createDirectories(root.resolve("no-pickles"));

        Run run = invoke("--seed-cache-from-dir", empty.toString(), "-ca", store.toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("Error: metadata store seeding failed: " + store
                + " holds 1 product and the seed holds none: publishing it would drop that product,"),
                run.err());
        // final review R1 L1: the remedy is singular at one product too
        assertTrue(run.err().contains("Pass --seed-force to publish it anyway (the product is"
                + " dropped), or seed from a source that offers it ("), run.err());
        assertFalse(run.err().contains(".staging"), run.err());
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(store)),
                "the existing store must keep its bytes: " + run.err());
        assertOnlyTheStore(store);

        Path ctOnly = Files.createDirectories(root.resolve("ct-only"));
        writeCtPackage(ctOnly, "sdtmct-2024-12-20");
        Run overwrite = invoke("--seed-cache-from-dir", ctOnly.toString(), "-ca", store.toString(),
                "--seed-overwrite");

        assertEquals(1, overwrite.exitCode(), overwrite.err());
        assertTrue(overwrite.err().contains(
                "holds 1 product and the seed holds none: publishing it would drop that product,"),
                overwrite.err());
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(store)),
                "the existing store must keep its bytes: " + overwrite.err());
        assertOnlyTheStore(store);
    }


    /**
     * The H1 refusal does not reach a CT-only refresh over a store whose products are carried: the
     * store's register is this build's, so its product stays and the new package joins it.
     */
    @Test
    void aCtOnlyRefreshCarryingTheProductsIsPublished(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("metadata-cache.zip");
        assertEquals(0,
                invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca", store.toString())
                        .exitCode());
        Path ctOnly = Files.createDirectories(root.resolve("ct-only"));
        writeCtPackage(ctOnly, "sdtmct-2024-12-20");

        Run run = invoke("--seed-cache-from-dir", ctOnly.toString(), "-ca", store.toString());

        assertFalse(run.err().contains("Error:"), run.err());
        assertTrue(run.err().contains("seeded 0 products (1 carried), 1 CT packages fetched"),
                run.err());
        try (MetadataStore s = MetadataStore.open(store))
        {
            assertTrue(s.product("standards/sdtmig/3-4").isPresent(), run.err());
            assertTrue(s.ctPackage("sdtmct-2024-12-20").isPresent(), run.err());
        }
    }


    /**
     * RV-CLI-SEED L5: a refusal by the engine (here a NEWER-format store) leaves the store's bytes
     * and no staging file beside it.
     */
    @Test
    void aRefusedSeedLeavesTheStoreAndNoStagingFile(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        assertEquals(0,
                invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca", store.toString())
                        .exitCode());
        int current;
        try (MetadataStore s = MetadataStore.open(store))
        {
            current = s.manifest().formatVersion();
        }
        relabelFormatVersion(store, current + 1);
        byte[] before = Files.readAllBytes(store);

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("newer build"), run.err());
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(store)), run.err());
        assertOnlyTheStore(store);
    }


    /**
     * RV-CLI-SEED L1: the engine's warning about an unreadable existing store names the file it was
     * given; the operator reads the real target, never the staging file that is gone.
     */
    @Test
    void aWarningNamesTheTargetNotTheStagingFile(@TempDir Path root) throws Exception
    {
        Path store = Files.createDirectories(root.resolve("store")).resolve("metadata-cache.zip");
        Files.writeString(store, "not a zip");

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("  warning: " + store + ": existing store is unreadable"),
                run.err());
        assertFalse(run.err().contains(".staging"), run.err());
        assertOnlyTheStore(store);
    }


    /**
     * RV-CLI-SEED L2, RV-SEEDFIX M1, RV-SEEDFOLD-confirm L-a/L-d: the staging files an interrupted
     * run left beside the store (Ctrl-C, kill — no {@code finally} runs) are swept by the next run
     * when their lock is free and the LOCK file is an hour old, however young the staging file
     * (L-d); a set without a lock file when it is a day old. Not a set whose lock file is young,
     * however old its staging file (L-a: on Windows the baseline copy keeps the store's mtime), nor
     * a lock-less set younger than a day. Another store's are not swept either, also where that
     * store's name only extends this one's ({@code metadata-cache.zip1}, in both the separator
     * naming and the earlier one without).
     */
    @Test
    void aStaleStagingFileIsSweptByTheNextRun(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        Path dir = Files.createDirectories(store.getParent());
        aged(Files.writeString(dir.resolve("metadata-cache.zip.8123.staging"), "interrupted"));
        aged(Files.writeString(dir.resolve("metadata-cache.zip.8123.staging77.seeding"), "x"));
        aged(Files.writeString(dir.resolve("metadata-cache.zip.8123.staging.lock"), ""));
        // L-d: the lock file an hour old and free, the staging file young: a dead run's
        Files.writeString(dir.resolve("metadata-cache.zip.5.staging"), "young, its run dead");
        agedBy(Files.writeString(dir.resolve("metadata-cache.zip.5.staging.lock"), ""), 2);
        // no lock file, a day old: a leftover of its own
        aged(Files.writeString(dir.resolve("metadata-cache.zip.6.staging"), "lock-less"));
        List<Path> kept = List.of(
                aged(Files.writeString(dir.resolve("other.zip1.staging"), "not ours")),
                aged(Files.writeString(dir.resolve("metadata-cache.zip1.8123.staging"), "zip1's")),
                aged(Files.writeString(dir.resolve("metadata-cache.zip18123.staging"), "zip1's")),
                Files.writeString(dir.resolve("metadata-cache.zip.9.staging"), "young"),
                agedBy(Files.writeString(dir.resolve("metadata-cache.zip.7.staging"), "lock-less"),
                        2),
                // L-a: a staging file as old as the store it copies, its lock file fresh
                aged(Files.writeString(dir.resolve("metadata-cache.zip.4711.staging"), "a copy")),
                Files.writeString(dir.resolve("metadata-cache.zip.4711.staging.lock"), ""));

        Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString());

        assertEquals(0, run.exitCode(), run.err());
        List<Path> expected = new java.util.ArrayList<>(kept);
        expected.add(store);
        try (var listing = Files.list(dir))
        {
            assertEquals(expected.stream().sorted().toList(), listing.sorted().toList(),
                    "the stale staging files are gone, another store's and a young one are not");
        }
    }


    /**
     * RV-SEEDFIX M1: a live run's staging files — its lock held (here by this JVM, as a concurrent
     * run in another process holds it) — survive another run's sweep, however old: the victim would
     * otherwise seed without its baseline and publish a store that drops products.
     */
    @Test
    void aLiveRunsStagingFilesSurviveAConcurrentSweep(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        Path dir = Files.createDirectories(store.getParent());
        Path staging = aged(Files.writeString(dir.resolve("metadata-cache.zip.8123.staging"),
                "a live run's baseline"));
        Path seeding = aged(
                Files.writeString(dir.resolve("metadata-cache.zip.8123.staging77.seeding"), "x"));
        Path lockFile = dir.resolve("metadata-cache.zip.8123.staging.lock");
        try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(lockFile,
                java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE);
                java.nio.channels.FileLock held = channel.lock())
        {
            assertTrue(held.isValid());
            aged(lockFile);

            Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                    store.toString());

            assertEquals(0, run.exitCode(), run.err());
            assertEquals("a live run's baseline", Files.readString(staging), run.err());
            assertTrue(Files.exists(seeding), run.err());
            assertTrue(Files.exists(lockFile), run.err());
        }
    }


    /**
     * RV-SEEDFOLD-confirm L-c: a live run's staging files survive another run's sweep when its lock
     * is held by ANOTHER PROCESS — the case the lock exists for, which a lock held by this JVM
     * never reaches (the probe's {@code tryLock} answers {@code null} instead of throwing).
     */
    @Test
    void aStagingSetLockedByAnotherProcessSurvivesTheSweep(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        Path dir = Files.createDirectories(store.getParent());
        Path staging = aged(Files.writeString(dir.resolve("metadata-cache.zip.8123.staging"),
                "another process's baseline"));
        Path lockFile = aged(
                Files.writeString(dir.resolve("metadata-cache.zip.8123.staging.lock"), ""));
        try (ChildJvmLock held = ChildJvmLock.hold(lockFile))
        {
            Run run = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                    store.toString());

            assertEquals(0, run.exitCode(), run.err());
            assertTrue(held.isAlive(), "the child held the lock through the sweep");
            assertEquals("another process's baseline", Files.readString(staging), run.err());
            assertTrue(Files.exists(lockFile), run.err());
        }
    }


    /** Backdates {@code aFile} two days: older than the sweep's age floors. */
    private static Path aged(Path aFile) throws IOException
    {
        return agedBy(aFile, 48);
    }


    /** Backdates {@code aFile} by {@code aHours} hours. */
    private static Path agedBy(Path aFile, int aHours) throws IOException
    {
        Files.setLastModifiedTime(aFile, java.nio.file.attribute.FileTime
                .from(java.time.Instant.now().minus(java.time.Duration.ofHours(aHours))));
        return aFile;
    }


    /**
     * RV-SEEDFIX M2 (coordinator ruling, precedent: the rule editor refuses an incomplete seed
     * while a store is open): a seed that keeps SOME of the existing store's products, dropping the
     * rest, is refused like one that drops every one — the source offers only part of what a store
     * corrected under another errata register held (a partial pickle folder; a Library fetch that
     * failed), or {@code --seed-overwrite} ignores the store's own. Exit 1, the message names the
     * dropped products and the remedy, the store keeps its bytes, nothing is left beside it; a dry
     * run reports the same refusal.
     */
    @Test
    void aSeedThatWouldDropSomeProductsIsRefusedAndTheStoreKept(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        Path both = Files.createDirectories(root.resolve("both"));
        writeStandards(both, List.of("sdtmig/3-3", "sdtmig/3-4"));
        writeCtPackage(both, "sdtmct-2024-09-27");
        Run first = invoke("--seed-cache-from-dir", both.toString(), "-ca", store.toString());
        assertEquals(0, first.exitCode(), first.err());
        byte[] seeded = Files.readAllBytes(store);
        relabelErrataRegister(store, OTHER_ERRATA);
        byte[] before = Files.readAllBytes(store);
        String partial = pickleDir(root).toString();

        Run run = invoke("--seed-cache-from-dir", partial, "-ca", store.toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("Error: metadata store seeding failed: " + store
                + " holds 2 products and the seed would drop 1 of them, [standards/sdtmig/3-3]: the"
                + " source does not offer it"), run.err());
        assertTrue(run.err().contains("so the store is unchanged. Pass --seed-force to publish it"
                + " anyway (the product is dropped), or seed from a source that offers it ("),
                run.err());
        assertFalse(run.err().contains("delete the store first"), run.err());
        assertFalse(run.err().contains(".staging"), run.err());
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(store)), run.err());
        assertOnlyTheStore(store);

        Run dryRun = invoke("--seed-cache-from-dir", partial, "-ca", store.toString(),
                "--seed-dry-run");
        assertEquals(1, dryRun.exitCode(), dryRun.err());
        assertTrue(dryRun.err().contains("the seed would drop 1 of them"), dryRun.err());
        assertTrue(dryRun.err().contains("Pass --seed-force"), dryRun.err());

        // This build's register: the products are carried, but --seed-overwrite ignores them.
        Files.write(store, seeded);
        Run overwrite = invoke("--seed-cache-from-dir", partial, "-ca", store.toString(),
                "--seed-overwrite");
        assertEquals(1, overwrite.exitCode(), overwrite.err());
        assertTrue(overwrite.err().contains("[standards/sdtmig/3-3]"), overwrite.err());
        assertTrue(java.util.Arrays.equals(seeded, Files.readAllBytes(store)), overwrite.err());
        assertOnlyTheStore(store);

        // ...and without it, the one the source does not offer is carried: published (the
        // carry is a warning, so the exit code is 1 - but no refusal).
        Run carried = invoke("--seed-cache-from-dir", partial, "-ca", store.toString());
        assertFalse(carried.err().contains("Error:"), carried.err());
        assertTrue(
                carried.err().contains(
                        "Metadata store seeded at " + store + ": seeded 1 products (1 carried)"),
                carried.err());
    }


    /**
     * RV-SEEDFIX L1, narrowed by RV-SEEDFOLD-confirm MED-A (coordinator ruling, review option (a)):
     * a store written by a NEWER build holds products this build cannot list, so a seed that holds
     * none must not replace it under {@code --seed-overwrite}'s deliberate downgrade. An OLDER
     * store holds nothing this build can serve: a CT-only source re-seeds it, as before L1 (the NS5
     * "re-seeded once" contract). With products the downgrade stays the explicit path
     * ({@link #reseedingAnOldStoreExitsZeroAndANewerStoreIsRefusedUntilOverwrite}).
     */
    @Test
    void aNewerStoreIsNotReplacedByASeedWithoutProductsAnOlderOneIs(@TempDir Path root)
        throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        assertEquals(0,
                invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca", store.toString())
                        .exitCode());
        int current;
        try (MetadataStore s = MetadataStore.open(store))
        {
            current = s.manifest().formatVersion();
        }
        Path ctOnly = Files.createDirectories(root.resolve("ct-only"));
        writeCtPackage(ctOnly, "sdtmct-2024-12-20");

        relabelFormatVersion(store, current + 1);
        byte[] newer = Files.readAllBytes(store);
        Run downgrade = invoke("--seed-cache-from-dir", ctOnly.toString(), "-ca", store.toString(),
                "--seed-overwrite");
        assertEquals(1, downgrade.exitCode(), downgrade.err());
        assertTrue(downgrade.err().contains(store + " is a format " + (current + 1)
                + " store, whose products this build cannot list, and the seed holds no product"),
                downgrade.err());
        assertTrue(java.util.Arrays.equals(newer, Files.readAllBytes(store)), downgrade.err());
        assertOnlyTheStore(store);

        relabelFormatVersion(store, 1);
        Run upgrade = invoke("--seed-cache-from-dir", ctOnly.toString(), "-ca", store.toString());
        assertEquals(0, upgrade.exitCode(), upgrade.err());
        assertFalse(upgrade.err().contains("Error:"), upgrade.err());
        try (MetadataStore s = MetadataStore.open(store))
        {
            assertEquals(current, s.manifest().formatVersion(),
                    "re-seeded: the store opens at this build's format again");
            assertEquals(List.of("sdtmct-2024-12-20"), s.publishedCtPackages(), upgrade.err());
        }
        assertOnlyTheStore(store);
    }


    /**
     * RV-CLI-SEED L4 (a): an empty seed into a store several new directories deep removes every
     * level it created, and none that existed before.
     */
    @Test
    void anEmptySeedRemovesEveryDirectoryLevelItCreated(@TempDir Path root) throws Exception
    {
        Path existing = Files.createDirectories(root.resolve("existing"));
        Path store = existing.resolve("new").resolve("a").resolve("b").resolve("store.zip");
        Path empty = Files.createDirectories(root.resolve("no-pickles"));

        Run run = invoke("--seed-cache-from-dir", empty.toString(), "-ca", store.toString());

        assertEquals(1, run.exitCode(), run.err());
        assertFalse(Files.exists(existing.resolve("new")), run.err());
        assertTrue(Files.isDirectory(existing), "a directory that existed before stays");
    }


    /**
     * SL-C12 / SL-C6: {@code --seed-force} publishes a seed that drops products the store holds.
     * Each dropped product gets a {@code dropped:} line, never a warning, so the loss itself exits
     * 0; a dry run with it lists the same lines and touches nothing; and it also covers the loss
     * {@code --seed-overwrite} causes by ignoring the store's own products.
     */
    @Test
    void forcePublishesASeedThatDropsSomeProductsAndListsThem(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        Path both = Files.createDirectories(root.resolve("both"));
        writeStandards(both, List.of("sdtmig/3-3", "sdtmig/3-4"));
        writeCtPackage(both, "sdtmct-2024-09-27");
        assertEquals(0, invoke("--seed-cache-from-dir", both.toString(), "-ca", store.toString())
                .exitCode());
        byte[] seeded = Files.readAllBytes(store);
        relabelErrataRegister(store, OTHER_ERRATA);
        byte[] before = Files.readAllBytes(store);
        String partial = pickleDir(root).toString();

        Run dryRun = invoke("--seed-cache-from-dir", partial, "-ca", store.toString(),
                "--seed-dry-run", "--seed-force");
        assertEquals(0, dryRun.exitCode(), dryRun.err());
        assertTrue(dryRun.err().contains("\n  dropped: standards/sdtmig/3-3"), dryRun.err());
        assertFalse(dryRun.err().contains("Error:"), dryRun.err());
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(store)), dryRun.err());

        Run run = invoke("--seed-cache-from-dir", partial, "-ca", store.toString(), "--seed-force");

        assertEquals(0, run.exitCode(), run.err());
        assertFalse(run.err().contains("Error:"), run.err());
        assertTrue(run.err().contains("\n  dropped: standards/sdtmig/3-3"), run.err());
        assertFalse(run.err().contains("dropped: standards/sdtmig/3-4"), run.err());
        assertFalse(run.err().contains("warning: dropped"), run.err());
        try (MetadataStore s = MetadataStore.open(store))
        {
            assertTrue(s.product("standards/sdtmig/3-4").isPresent(), run.err());
            assertFalse(s.product("standards/sdtmig/3-3").isPresent(), run.err());
        }
        assertOnlyTheStore(store);

        // --seed-overwrite ignores the store's own products: the same loss, the same override.
        Files.write(store, seeded);
        Run overwrite = invoke("--seed-cache-from-dir", partial, "-ca", store.toString(),
                "--seed-overwrite", "--seed-force");
        assertEquals(0, overwrite.exitCode(), overwrite.err());
        assertTrue(overwrite.err().contains("\n  dropped: standards/sdtmig/3-3"), overwrite.err());
        try (MetadataStore s = MetadataStore.open(store))
        {
            assertFalse(s.product("standards/sdtmig/3-3").isPresent(), overwrite.err());
        }
        assertOnlyTheStore(store);
    }


    /**
     * SL-C12: a seed holding no product over a store holding some is published under
     * {@code --seed-force}, every held product listed; a NEWER build's store under
     * {@code --seed-overwrite --seed-force} too, its products named as unlistable.
     */
    @Test
    void forcePublishesAProductLessSeedAndANewerStoresReplacement(@TempDir Path root)
        throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        assertEquals(0,
                invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca", store.toString())
                        .exitCode());
        int current;
        try (MetadataStore s = MetadataStore.open(store))
        {
            current = s.manifest().formatVersion();
        }
        relabelErrataRegister(store, OTHER_ERRATA);
        Path ctOnly = Files.createDirectories(root.resolve("ct-only"));
        writeCtPackage(ctOnly, "sdtmct-2024-12-20");

        Run none = invoke("--seed-cache-from-dir", ctOnly.toString(), "-ca", store.toString(),
                "--seed-force");
        assertEquals(0, none.exitCode(), none.err());
        assertTrue(none.err().contains("\n  dropped: standards/sdtmig/3-4"), none.err());
        try (MetadataStore s = MetadataStore.open(store))
        {
            assertFalse(s.product("standards/sdtmig/3-4").isPresent(), none.err());
        }

        assertEquals(0, invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString(), "--seed-overwrite").exitCode());
        relabelFormatVersion(store, current + 1);
        Run newer = invoke("--seed-cache-from-dir", ctOnly.toString(), "-ca", store.toString(),
                "--seed-overwrite", "--seed-force");
        assertEquals(0, newer.exitCode(), newer.err());
        assertTrue(
                newer.err()
                        .contains("\n  dropped: the products of the format " + (current + 1)
                                + " store at " + store + ", which this build cannot list"),
                newer.err());
        try (MetadataStore s = MetadataStore.open(store))
        {
            assertEquals(current, s.manifest().formatVersion(), newer.err());
        }
        assertOnlyTheStore(store);
    }


    /**
     * SL-C12: {@code --seed-force} overrides product loss only. A seed that yields nothing stays
     * refused, and the engine's own refusal of a NEWER build's store still names
     * {@code --seed-overwrite}, the store keeping its bytes in both cases.
     */
    @Test
    void forceOverridesNeitherAnEmptySeedNorTheNewerStoreRefusal(@TempDir Path root)
        throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        assertEquals(0,
                invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca", store.toString())
                        .exitCode());
        byte[] seeded = Files.readAllBytes(store);
        Path empty = Files.createDirectories(root.resolve("no-pickles"));

        Run nothing = invoke("--seed-cache-from-dir", empty.toString(), "-ca", store.toString(),
                "--seed-overwrite", "--seed-force");
        assertEquals(1, nothing.exitCode(), nothing.err());
        assertTrue(nothing.err().contains("Error: the seed source yielded no metadata"),
                nothing.err());
        assertTrue(java.util.Arrays.equals(seeded, Files.readAllBytes(store)), nothing.err());
        assertOnlyTheStore(store);

        int current;
        try (MetadataStore s = MetadataStore.open(store))
        {
            current = s.manifest().formatVersion();
        }
        relabelFormatVersion(store, current + 1);
        byte[] newer = Files.readAllBytes(store);
        Run refused = invoke("--seed-cache-from-dir", pickleDir(root).toString(), "-ca",
                store.toString(), "--seed-force");
        assertEquals(1, refused.exitCode(), refused.err());
        assertTrue(refused.err().contains("newer build"), refused.err());
        assertTrue(
                refused.err().contains(
                        "Pass --seed-overwrite to replace it deliberately, or upgrade this tool."),
                refused.err());
        assertTrue(java.util.Arrays.equals(newer, Files.readAllBytes(store)), refused.err());
        assertOnlyTheStore(store);
    }


    /** Outside a seed run {@code --seed-force} forces nothing, and the ignore note says so. */
    @Test
    void seedForceOnAValidateRunJoinsTheIgnoreNote()
    {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        CdiscValidate.Args.parse(new String[]
        {
                "-d", "/tmp", "--seed-force"
        }, new PrintStream(err, true, StandardCharsets.UTF_8));

        assertTrue(
                err.toString(StandardCharsets.UTF_8)
                        .contains("Note: ignoring unsupported options: --seed-force"),
                err.toString(StandardCharsets.UTF_8));
    }


    /**
     * SL-C14: a store another program publishes while the seed runs is never overwritten — with or
     * without a loss, with or without {@code --seed-force}. The seed exits 1 with one message, the
     * other writer's bytes stay, and no staging file is left.
     */
    @Test
    void aStoreReplacedDuringTheSeedIsNeverOverwritten(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("store").resolve("metadata-cache.zip");
        Path full = pickleDir(root);
        assertEquals(0, invoke("--seed-cache-from-dir", full.toString(), "-ca", store.toString())
                .exitCode());
        byte[] other = Files.readAllBytes(store);
        other = java.util.Arrays.copyOf(other, other.length + 1);
        String refusal = "Error: metadata store seeding failed: the store at " + store
                + " changed during the seed; nothing was published. Seed again.";

        // No loss, no force.
        Run plain = invoke(new TamperingArchives(full, store, other), "--seed-cache", "-ca",
                store.toString());
        assertEquals(1, plain.exitCode(), plain.err());
        assertEquals(1, occurrences(plain.err(), refusal), plain.err());
        assertTrue(java.util.Arrays.equals(other, Files.readAllBytes(store)), plain.err());
        assertOnlyTheStore(store);

        // A loss under --seed-force: the force does not override it.
        Files.delete(store);
        Path both = Files.createDirectories(root.resolve("both"));
        writeStandards(both, List.of("sdtmig/3-3", "sdtmig/3-4"));
        writeCtPackage(both, "sdtmct-2024-09-27");
        assertEquals(0, invoke("--seed-cache-from-dir", both.toString(), "-ca", store.toString())
                .exitCode());
        relabelErrataRegister(store, OTHER_ERRATA);
        byte[] lossy = Files.readAllBytes(store);
        byte[] otherLossy = java.util.Arrays.copyOf(lossy, lossy.length + 1);
        Run forced = invoke(new TamperingArchives(full, store, otherLossy), "--seed-cache", "-ca",
                store.toString(), "--seed-force");
        assertEquals(1, forced.exitCode(), forced.err());
        assertEquals(1, occurrences(forced.err(), refusal), forced.err());
        assertFalse(forced.err().contains("dropped:"), forced.err());
        assertTrue(java.util.Arrays.equals(otherLossy, Files.readAllBytes(store)), forced.err());
        assertOnlyTheStore(store);

        // Deleted during the seed: the same refusal, no raw NoSuchFileException (forced, so the
        // loss against the two-product store does not refuse first).
        Run deleted = invoke(new TamperingArchives(full, store, null), "--seed-cache", "-ca",
                store.toString(), "--seed-force");
        assertEquals(1, deleted.exitCode(), deleted.err());
        assertEquals(1, occurrences(deleted.err(), refusal), deleted.err());
        assertFalse(deleted.err().contains("NoSuchFile"), deleted.err());
        assertFalse(Files.exists(store), deleted.err());

        // Absent at the start and published during the seed.
        Run created = invoke(new TamperingArchives(full, store, other), "--seed-cache", "-ca",
                store.toString());
        assertEquals(1, created.exitCode(), created.err());
        assertEquals(1, occurrences(created.err(), refusal), created.err());
        assertTrue(java.util.Arrays.equals(other, Files.readAllBytes(store)), created.err());
        assertOnlyTheStore(store);
    }


    private static int occurrences(String aText, String aPart)
    {
        int count = 0;
        for (int at = aText.indexOf(aPart); at >= 0; at = aText.indexOf(aPart, at + 1))
        {
            count++;
        }
        return count;
    }

    /**
     * An archive seam whose source, when the seeder resolves it (after the baseline copy), plays
     * another program publishing the store: it writes {@code replacement} over the target, or
     * deletes it when {@code null}.
     */
    private static final class TamperingArchives implements CdiscValidate.PickleArchives
    {

        private final Path dir;

        private final Path target;

        private final byte @org.jspecify.annotations.Nullable [] replacement;

        TamperingArchives(Path aDir, Path aTarget,
                byte @org.jspecify.annotations.Nullable [] aReplacement)
        {
            dir = aDir;
            target = aTarget;
            replacement = aReplacement;
        }


        @Override
        public net.cumba.cdisc.metadata.store.pickle.PickleSource forRepo(String aRepo,
                @org.jspecify.annotations.Nullable String aRef, String aRepoPath,
                @org.jspecify.annotations.Nullable String aArchiveUrlTemplate,
                @org.jspecify.annotations.Nullable Path aWorkDir)
        {
            return new net.cumba.cdisc.metadata.store.pickle.PickleSource()
            {

                private boolean tampered;

                @Override
                public Path resolve() throws IOException
                {
                    if (!tampered)
                    {
                        tampered = true;
                        if (replacement == null)
                        {
                            Files.delete(target);
                        }
                        else
                        {
                            Files.write(target, replacement);
                        }
                    }
                    return dir;
                }


                @Override
                public void close()
                {
                    // Nothing to release: the directory is the test's.
                }
            };
        }
    }

    static void assertOnlyTheStore(Path aStore) throws IOException
    {
        try (var listing = Files.list(aStore.getParent()))
        {
            assertEquals(List.of(aStore), listing.toList(), "no staging file may be left behind");
        }
    }


    /** Rewrites the store's recorded errata register digest (this build's) to {@code aDigest}. */
    private static void relabelErrataRegister(Path aStore, String aDigest) throws IOException
    {
        String current = net.cumba.cdisc.metadata.store.seed.StoreErrata.shippedDigest();
        rewriteManifest(aStore, manifest -> manifest.replace(current, aDigest));
    }


    /** A {@code standards_details.pkl} holding one IG under {@code key}, with the given classes. */
    private static void writeStandards(Path aDir, String aKey, List<Map<String, Object>> aClasses)
        throws IOException
    {
        Map<String, Object> self = new LinkedHashMap<>();
        self.put("href", "/mdr/" + aKey);
        Map<String, Object> links = new LinkedHashMap<>();
        links.put("self", self);
        Map<String, Object> ig = new LinkedHashMap<>();
        ig.put("_links", links);
        ig.put("name", "SDTMIG");
        if (!aClasses.isEmpty())
        {
            ig.put("classes", aClasses);
        }
        Map<String, Object> standards = new LinkedHashMap<>();
        standards.put("standards/" + aKey, ig);
        Files.write(aDir.resolve("standards_details.pkl"), new Pickler().dumps(standards));
    }


    /** A {@code standards_details.pkl} holding one class-less IG per key. */
    private static void writeStandards(Path aDir, List<String> aKeys) throws IOException
    {
        Map<String, Object> standards = new LinkedHashMap<>();
        for (String key : aKeys)
        {
            Map<String, Object> self = new LinkedHashMap<>();
            self.put("href", "/mdr/" + key);
            Map<String, Object> links = new LinkedHashMap<>();
            links.put("self", self);
            Map<String, Object> ig = new LinkedHashMap<>();
            ig.put("_links", links);
            ig.put("name", "SDTMIG");
            standards.put("standards/" + key, ig);
        }
        Files.write(aDir.resolve("standards_details.pkl"), new Pickler().dumps(standards));
    }


    private static void writeCtPackage(Path aDir, String aPackage) throws IOException
    {
        Map<String, Object> ct = new LinkedHashMap<>();
        ct.put("package", aPackage);
        ct.put("codelists", List.of());
        Files.write(aDir.resolve(aPackage + ".pkl"), new Pickler().dumps(ct));
    }
}
