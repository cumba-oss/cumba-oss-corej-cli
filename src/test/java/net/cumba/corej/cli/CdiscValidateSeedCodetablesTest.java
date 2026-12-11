package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.cumba.cdisc.metadata.store.CodetableEdition;
import net.cumba.cdisc.metadata.store.CodetableFixtures;
import net.cumba.cdisc.metadata.store.CodetableState;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.MetadataStoreFixtures;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoreProvenance;
import net.cumba.cdisc.metadata.store.StoredCodetables;
import net.cumba.cdisc.metadata.store.seed.StoreCodetablesUpdate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end coverage of the CLI's {@code --seed-codetables} maintenance mode
 * (PLAN-feature-corej-cli-codetables-update, gap SRW-G3): the codetables-only update of an existing
 * store. Driven through {@link OfflineCli}, so the option wiring, the mutual exclusions, the target
 * resolution, the staged write and the exit codes are exercised together; the store class itself
 * ({@link StoreCodetablesUpdate}) has its own tests in the store module.
 */
@org.junit.jupiter.api.extension.ExtendWith(WorkingDirectoryStaysCleanExtension.class)
@org.junit.jupiter.api.extension.ExtendWith(HomeStaysCleanExtension.class)
class CdiscValidateSeedCodetablesTest
{

    /** The store's codetables part and its manifest: the two entries the update rewrites. */
    private static final String CODETABLES = "ct/codetables.json";

    private static final String MANIFEST = "manifest.json";

    /** The provenance source of the codetables line (the store module's package-private name). */
    private static final String CODETABLES_PROVENANCE = "store-codetables";

    private static final String SEED_FIRST = "Seed one first with --seed-cache, "
            + "--seed-cache-from-dir or --seed-cache-from-api.";

    private record Run(int exitCode, String err)
    {
    }

    private static Run invoke(String... aArgs) throws Exception
    {
        return invoke(StoreCodetablesUpdate::update, aArgs);
    }


    private static Run invoke(CdiscValidate.CodetablesUpdates aUpdates, String... aArgs)
        throws Exception
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code;
        try (PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
                PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8))
        {
            code = OfflineCli.run(aArgs, o, e, aUpdates);
        }
        assertEquals("", out.toString(StandardCharsets.UTF_8),
                "a maintenance mode prints no " + "report to stdout");
        return new Run(code, err.toString(StandardCharsets.UTF_8));
    }


    /**
     * The store file in a directory of its own under {@code aRoot}, so a test can check that no
     * staging file is left beside it (the folders live in {@code aRoot}).
     */
    private static Path storePath(Path aRoot) throws IOException
    {
        return Files.createDirectories(aRoot.resolve("store")).resolve("metadata-cache.zip");
    }


    /** A store holding products and CT packages, and no codetables part. */
    private static Path storeWithoutCodetables(Path aRoot) throws IOException
    {
        Path store = storePath(aRoot);
        MetadataStoreFixtures.populatedWriter().write(store);
        return store;
    }


    /** A store holding products, CT packages and a codetables part of two editions. */
    private static Path storeWithCodetables(Path aRoot) throws IOException
    {
        Path store = storePath(aRoot);
        MetadataStoreFixtures.populatedWriter().codetables(CodetableFixtures.seeded()).write(store);
        return store;
    }


    private static Map<String, byte[]> entries(Path aStore) throws IOException
    {
        Map<String, byte[]> entries = new TreeMap<>();
        try (ZipFile zip = new ZipFile(aStore.toFile()))
        {
            Enumeration<? extends ZipEntry> names = zip.entries();
            while (names.hasMoreElements())
            {
                ZipEntry entry = names.nextElement();
                entries.put(entry.getName(), zip.getInputStream(entry).readAllBytes());
            }
        }
        return entries;
    }


    private static List<StoreProvenance> provenanceOf(Path aStore) throws IOException
    {
        try (MetadataStore opened = MetadataStore.open(aStore))
        {
            return opened.manifest().provenance();
        }
    }


    /** The env tier must be unset here, or the "no folder" cases would read it. */
    private static void assertNoCodetablesEnvironment()
    {
        assertNull(System.getenv(CdiscValidate.ENV_CODETABLES_DIR),
                "this test needs " + CdiscValidate.ENV_CODETABLES_DIR + " unset");
    }


    /**
     * ⭐ The mode's claim: the folder's editions reach the store's codetables part, the provenance
     * line is set, and every other entry of the store is copied byte for byte — no product or CT
     * package is touched, no source is read (the pickle seam denies every archive).
     */
    @Test
    void theCodetablesOfAnExistingStoreAreUpdatedAndNothingElse(@TempDir Path root) throws Exception
    {
        Path store = storeWithoutCodetables(root);
        Map<String, byte[]> before = entries(store);
        Path folder = CdiscValidateSeedCacheTest.codetablesDir(root);

        Run run = invoke("--seed-codetables", "-ca", store.toString(), "--codetables-dir",
                folder.toString());

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(run.err().contains("Metadata store codetables updated at " + store + ": "),
                run.err());
        assertTrue(run.err().contains("  codetables: read 1 editions from "
                + folder.toAbsolutePath() + ": DD@2023-06-30"), run.err());
        assertTrue(
                run.err().contains(
                        "  codetables: not a codetable mapping file, ignored: " + "Codes.xlsx"),
                run.err());
        StoredCodetables codetables = CdiscValidateSeedCacheTest.codetablesOf(store);
        assertEquals(CodetableState.SEEDED, codetables.state());
        assertEquals(List.of("DD"), ((StoredCodetables.Seeded) codetables).editions().stream()
                .map(CodetableEdition::id).toList());
        Map<String, byte[]> after = entries(store);
        TreeSet<String> expectedNames = new TreeSet<>(before.keySet());
        expectedNames.add(CODETABLES);
        assertEquals(expectedNames, after.keySet(), "the same entries, plus the codetables part");
        for (Map.Entry<String, byte[]> entry : before.entrySet())
        {
            if (!MANIFEST.equals(entry.getKey()))
            {
                assertArrayEquals(entry.getValue(), after.get(entry.getKey()),
                        "entry " + entry.getKey() + " is copied byte for byte");
            }
        }
        assertEquals(1,
                provenanceOf(store).stream()
                        .filter(line -> CODETABLES_PROVENANCE.equals(line.source())).count(),
                "the codetables provenance line is set");
        CdiscValidateSeedCacheTest.assertOnlyTheStore(store);
    }


    /** A dry run reads the folder and reports as a real run, and writes nothing. */
    @Test
    void aDryRunReportsAndWritesNothing(@TempDir Path root) throws Exception
    {
        Path store = storeWithoutCodetables(root);
        byte[] before = Files.readAllBytes(store);

        Run run = invoke("--seed-codetables", "--seed-dry-run", "-ca", store.toString(),
                "--codetables-dir", CdiscValidateSeedCacheTest.codetablesDir(root).toString());

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(
                run.err().contains("Metadata store codetables update (dry run) at " + store + ": "),
                run.err());
        assertTrue(run.err().contains("  codetables: read 1 editions from "), run.err());
        // T2 L1: the store class's own dry run - it names the real store and writes 0 bytes
        assertTrue(run.err().contains("-> " + store + " (0 bytes, 0 warnings)"), run.err());
        assertArrayEquals(before, Files.readAllBytes(store), "a dry run writes nothing");
        CdiscValidateSeedCacheTest.assertOnlyTheStore(store);
    }


    /** The folder is required: no option, environment or property names one ⇒ exit 2. */
    @Test
    void withoutACodetablesFolderTheModeIsAUsageError(@TempDir Path root) throws Exception
    {
        assertNoCodetablesEnvironment();
        Path store = storeWithoutCodetables(root);
        byte[] before = Files.readAllBytes(store);
        @Nullable
        String property = System.getProperty(CdiscValidate.SP_CODETABLES_DIR);
        System.clearProperty(CdiscValidate.SP_CODETABLES_DIR);
        try
        {
            Run run = invoke("--seed-codetables", "-ca", store.toString());

            assertEquals(2, run.exitCode(), run.err());
            assertTrue(
                    run.err().contains("Error: --seed-codetables needs a codetables folder: "
                            + "--codetables-dir, COREJ_CODETABLES_DIR or -Dcorej.codetablesDir"),
                    run.err());
            assertArrayEquals(before, Files.readAllBytes(store));
        }
        finally
        {
            if (property != null)
            {
                System.setProperty(CdiscValidate.SP_CODETABLES_DIR, property);
            }
        }
    }


    /**
     * The precedence is {@code --codetables-dir}'s: the property is read when no option names a
     * folder, and the option wins over it.
     */
    @Test
    void theFolderComesFromThePropertyAndTheOptionWinsOverIt(@TempDir Path root) throws Exception
    {
        assertNoCodetablesEnvironment();
        Path folder = CdiscValidateSeedCacheTest.codetablesDir(root);
        @Nullable
        String property = System.getProperty(CdiscValidate.SP_CODETABLES_DIR);
        try
        {
            Path store = storeWithoutCodetables(Files.createDirectory(root.resolve("a")));
            System.setProperty(CdiscValidate.SP_CODETABLES_DIR, folder.toString());
            Run fromProperty = invoke("--seed-codetables", "-ca", store.toString());
            assertEquals(0, fromProperty.exitCode(), fromProperty.err());
            assertEquals(CodetableState.SEEDED,
                    CdiscValidateSeedCacheTest.codetablesOf(store).state());

            Path other = storeWithoutCodetables(Files.createDirectory(root.resolve("b")));
            System.setProperty(CdiscValidate.SP_CODETABLES_DIR,
                    root.resolve("no-such-folder").toString());
            Run fromOption = invoke("--seed-codetables", "-ca", other.toString(),
                    "--codetables-dir", folder.toString());
            assertEquals(0, fromOption.exitCode(), fromOption.err());
            assertTrue(
                    fromOption.err().contains(
                            "  codetables: read 1 editions from " + folder.toAbsolutePath()),
                    fromOption.err());
        }
        finally
        {
            if (property == null)
            {
                System.clearProperty(CdiscValidate.SP_CODETABLES_DIR);
            }
            else
            {
                System.setProperty(CdiscValidate.SP_CODETABLES_DIR, property);
            }
        }
    }


    /** The fourth seed mode is mutually exclusive with each of the three others. */
    @Test
    void theModeExcludesEverySeedCacheMode(@TempDir Path root) throws Exception
    {
        Path store = storeWithoutCodetables(root);
        byte[] before = Files.readAllBytes(store);
        String folder = CdiscValidateSeedCacheTest.codetablesDir(root).toString();
        String pickles = CdiscValidateSeedCacheTest.pickleDir(root).toString();
        for (String[] other : List.of(new String[]
        {
                "--seed-cache"
        }, new String[]
        {
                "--seed-cache-from-dir", pickles
        }, new String[]
        {
                "--seed-cache-from-api"
        }))
        {
            List<String> args = new java.util.ArrayList<>(List.of("--seed-codetables", "-ca",
                    store.toString(), "--codetables-dir", folder));
            args.addAll(List.of(other));
            Run run = invoke(args.toArray(String[]::new));
            assertEquals(2, run.exitCode(), other[0] + ": " + run.err());
            assertTrue(run.err().contains("Error: --seed-cache, --seed-cache-from-dir, "
                    + "--seed-cache-from-api and --seed-codetables are mutually exclusive."),
                    run.err());
        }
        assertArrayEquals(before, Files.readAllBytes(store));
    }


    /** {@code --install-dictionaries} is the other maintenance mode: never both. */
    @Test
    void theModeExcludesInstallDictionaries(@TempDir Path root) throws Exception
    {
        Path store = storeWithoutCodetables(root);

        Run run = invoke("--seed-codetables", "--install-dictionaries", "-ca", store.toString(),
                "--codetables-dir", CdiscValidateSeedCacheTest.codetablesDir(root).toString(),
                "--dictionaries-dir", root.resolve("dictionaries").toString());

        assertEquals(2, run.exitCode(), run.err());
        assertTrue(run.err().contains("Error: --install-dictionaries and --seed-cache / "
                + "--seed-codetables are mutually exclusive."), run.err());
        assertFalse(Files.exists(root.resolve("dictionaries")), run.err());
    }


    /** {@code --seed-overwrite} ignores the existing store: the opposite of this mode. */
    @Test
    void seedOverwriteIsAUsageError(@TempDir Path root) throws Exception
    {
        Path store = storeWithoutCodetables(root);
        byte[] before = Files.readAllBytes(store);

        Run run = invoke("--seed-codetables", "--seed-overwrite", "-ca", store.toString(),
                "--codetables-dir", CdiscValidateSeedCacheTest.codetablesDir(root).toString());

        assertEquals(2, run.exitCode(), run.err());
        assertTrue(
                run.err().contains(
                        "Error: --seed-overwrite cannot be combined with " + "--seed-codetables"),
                run.err());
        assertArrayEquals(before, Files.readAllBytes(store));
    }


    /** CTU-C4: a server's store is its administrator's; the mode is local only. */
    @Test
    void remoteIsAUsageError(@TempDir Path root) throws Exception
    {
        Path store = storeWithoutCodetables(root);
        byte[] before = Files.readAllBytes(store);

        Run run = invoke("--seed-codetables", "--remote", "http://127.0.0.1:9", "-ca",
                store.toString(), "--codetables-dir",
                CdiscValidateSeedCacheTest.codetablesDir(root).toString());

        assertEquals(2, run.exitCode(), run.err());
        assertTrue(run.err().contains("Error: --seed-codetables is a local maintenance mode and "
                + "cannot be combined with --remote."), run.err());
        assertArrayEquals(before, Files.readAllBytes(store));
    }


    /**
     * The options only a source-reading seed uses, and {@code --seed-force}, are said to be
     * ignored; {@code --codetables-dir} is this mode's own and is not.
     */
    @Test
    void theSourceOptionsAreSaidToBeIgnored(@TempDir Path root) throws Exception
    {
        Path store = storeWithoutCodetables(root);

        Run run = invoke("--seed-codetables", "-ca", store.toString(), "--codetables-dir",
                CdiscValidateSeedCacheTest.codetablesDir(root).toString(), "--seed-ref", "main",
                "--seed-repo-path", "x", "--seed-archive-url-template", "t", "--seed-work-dir",
                root.resolve("work").toString(), "--seed-force");

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(run.err().contains("Note: ignoring unsupported options: --seed-ref, "
                + "--seed-repo-path, --seed-archive-url-template, --seed-work-dir, --seed-force"),
                run.err());
        assertFalse(Files.exists(root.resolve("work")), run.err());
    }


    /**
     * No store: exit 1 naming the target and how to get one — and, unlike a seed, no directory is
     * created for it.
     */
    @Test
    void withoutAStoreTheModeFailsAndCreatesNothing(@TempDir Path root) throws Exception
    {
        Path store = root.resolve("a").resolve("b").resolve("metadata-cache.zip");

        Run run = invoke("--seed-codetables", "-ca", store.toString(), "--codetables-dir",
                CdiscValidateSeedCacheTest.codetablesDir(root).toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("Error: there is no metadata store at "
                + store.toAbsolutePath() + ". " + SEED_FIRST), run.err());
        assertFalse(Files.exists(root.resolve("a")), "no directory is created for a missing store");
    }


    /**
     * A store holding no product and no CT package: exit 1 — never the seed's silent "not written"
     * for a report that yields nothing.
     */
    @Test
    void aStoreHoldingNoMetadataFailsTheModeUnchanged(@TempDir Path root) throws Exception
    {
        Path store = storePath(root);
        new MetadataStoreWriter().publishedCtPackages(List.of()).write(store);
        byte[] before = Files.readAllBytes(store);

        Run run = invoke("--seed-codetables", "-ca", store.toString(), "--codetables-dir",
                CdiscValidateSeedCacheTest.codetablesDir(root).toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains(
                "Error: the metadata store at " + store + " holds no metadata. " + SEED_FIRST),
                run.err());
        assertArrayEquals(before, Files.readAllBytes(store));
        CdiscValidateSeedCacheTest.assertOnlyTheStore(store);
    }


    /**
     * A folder of zero editions over a store holding codetables is refused by the store class: exit
     * 1 with its message, the store's bytes kept, no staging file left.
     */
    @Test
    void aFolderOfZeroEditionsOverHeldCodetablesIsRefused(@TempDir Path root) throws Exception
    {
        Path store = storeWithCodetables(root);
        byte[] before = Files.readAllBytes(store);
        Path empty = Files.createDirectory(root.resolve("empty"));

        Run run = invoke("--seed-codetables", "-ca", store.toString(), "--codetables-dir",
                empty.toString());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err()
                .contains("Error: metadata store codetables update failed: The folder "
                        + empty.toAbsolutePath() + " holds no readable codetable mapping file; the "
                        + "store's codetables (2 editions) are kept."),
                run.err());
        assertArrayEquals(before, Files.readAllBytes(store));
        CdiscValidateSeedCacheTest.assertOnlyTheStore(store);
    }


    /**
     * A newer build's store needs a newer tool; an older build's a full seed first. Neither remedy
     * names {@code --seed-overwrite}, which is a usage error in this mode.
     */
    @Test
    void aStoreOfAnotherFormatIsRefusedWithThisModesRemedy(@TempDir Path root) throws Exception
    {
        Path store = storeWithoutCodetables(root);
        int current;
        try (MetadataStore opened = MetadataStore.open(store))
        {
            current = opened.manifest().formatVersion();
        }
        String folder = CdiscValidateSeedCacheTest.codetablesDir(root).toString();

        CdiscValidateSeedCacheTest.relabelFormatVersion(store, current + 1);
        byte[] newer = Files.readAllBytes(store);
        Run fromNewer = invoke("--seed-codetables", "-ca", store.toString(), "--codetables-dir",
                folder);
        assertEquals(1, fromNewer.exitCode(), fromNewer.err());
        assertTrue(
                fromNewer.err()
                        .contains("Error: metadata store codetables update failed: "
                                + "metadata store " + store + " is format " + (current + 1)),
                fromNewer.err());
        assertTrue(fromNewer.err().contains("it was written by a newer build. Upgrade this tool."),
                fromNewer.err());
        assertFalse(fromNewer.err().contains("--seed-overwrite"), fromNewer.err());
        assertArrayEquals(newer, Files.readAllBytes(store));
        Run dryNewer = invoke("--seed-codetables", "--seed-dry-run", "-ca", store.toString(),
                "--codetables-dir", folder);
        assertEquals(1, dryNewer.exitCode(), dryNewer.err());
        assertTrue(
                dryNewer.err()
                        .contains("Error: metadata store codetables update failed: "
                                + "metadata store " + store + " is format " + (current + 1)),
                dryNewer.err());
        assertTrue(dryNewer.err().contains(" Upgrade this tool."), dryNewer.err());

        CdiscValidateSeedCacheTest.relabelFormatVersion(store, 1);
        Run fromOlder = invoke("--seed-codetables", "-ca", store.toString(), "--codetables-dir",
                folder);
        assertEquals(1, fromOlder.exitCode(), fromOlder.err());
        assertTrue(fromOlder.err().contains(
                "the store must be re-seeded. Seed it again with a " + "--seed-cache* mode first."),
                fromOlder.err());
        CdiscValidateSeedCacheTest.assertOnlyTheStore(store);
    }


    /** The remedy names nothing for a failure that is no format refusal. */
    @Test
    void theRemedyIsEmptyForAnyOtherFailure()
    {
        assertEquals("", CdiscValidate.codetablesRefusalRemedy(new IOException("disk full")));
        assertEquals("", CdiscValidate.codetablesRefusalRemedy(
                new IOException("wrapped", new IllegalStateException("cause"))));
        assertEquals(" Upgrade this tool.",
                CdiscValidate
                        .codetablesRefusalRemedy(new IOException("wrapped",
                                new net.cumba.cdisc.metadata.store.StoreFormatException(
                                        Path.of("s.zip"), 99, 5))),
                "a format refusal carried as the cause is found too");
    }


    /**
     * SL-C14 on this mode's path (CTU-C6): another program publishes (or deletes) the store after
     * the run read the target's state and before it moves the update over it. The publication is
     * refused, exit 1, and the other program's bytes (or its deletion) stand.
     */
    @Test
    void aStoreReplacedDuringTheUpdateIsNotOverwritten(@TempDir Path root) throws Exception
    {
        Path store = storeWithoutCodetables(root);
        byte[] other = "another program's store".getBytes(StandardCharsets.UTF_8);
        String folder = CdiscValidateSeedCacheTest.codetablesDir(root).toString();

        Run replaced = invoke(tampering(store, other), "--seed-codetables", "-ca", store.toString(),
                "--codetables-dir", folder);

        assertEquals(1, replaced.exitCode(), replaced.err());
        assertTrue(
                replaced.err().contains("Error: metadata store codetables update failed: the "
                        + "store at " + store + " changed during the seed; nothing was published."),
                replaced.err());
        assertArrayEquals(other, Files.readAllBytes(store), "the other program's bytes stand");
        CdiscValidateSeedCacheTest.assertOnlyTheStore(store);

        Path deleted = storeWithoutCodetables(Files.createDirectory(root.resolve("deleted")));
        Run gone = invoke(tampering(deleted, null), "--seed-codetables", "-ca", deleted.toString(),
                "--codetables-dir", folder);
        assertEquals(1, gone.exitCode(), gone.err());
        assertTrue(gone.err().contains("changed during the seed; nothing was published."),
                gone.err());
        assertFalse(Files.exists(deleted), "the deletion stands");
        try (var listing = Files.list(deleted.getParent()))
        {
            assertEquals(List.of(), listing.toList(), "no staging file may be left behind");
        }
    }


    /**
     * An update seam that first plays another program writing {@code aReplacement} over the target
     * (or deleting it, when {@code null}) — after {@code runSeeder} read the target's state — and
     * then updates the staging copy as production does.
     */
    private static CdiscValidate.CodetablesUpdates tampering(Path aTarget,
            byte @Nullable [] aReplacement)
    {
        return (aStore, aStaged, aFolder, aDryRun) ->
        {
            if (aReplacement == null)
            {
                Files.delete(aTarget);
            }
            else
            {
                Files.write(aTarget, aReplacement);
            }
            return StoreCodetablesUpdate.update(aStore, aStaged, aFolder, aDryRun);
        };
    }
}
