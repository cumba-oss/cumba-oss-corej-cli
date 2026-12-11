package net.cumba.corej.cli;

import java.io.IOException;
import java.io.PrintStream;
import net.cumba.cdisc.metadata.store.seed.StoreCodetablesUpdate;
import net.cumba.datatable.dictionary.convert.DictionarySource;

/**
 * Runs the CLI with dictionary downloads <b>denied</b>.
 *
 * <p>
 * ⚠⚠ Every end-to-end case in this module must go through here rather than through
 * {@link CdiscValidate#run(String[], java.io.PrintStream, java.io.PrintStream)}, whose seam is the
 * production one — real HTTP to NCI EVS and precisionFDA. The reason is not politeness towards
 * those hosts. {@code installTargetDir} ends at the CWD-relative {@code ./dictionaries}, so the
 * single negated conditional {@code if (args.installDictionaries)} in {@code run} sends an
 * <em>ordinary validate case</em> down the credential-free download path: with the production seam
 * that case downloads three dictionaries into the module root, is killed by the mutation-testing
 * timeout part-way through, and leaves a half-written store that becomes the next JVM's ambient
 * state. That is the mechanism behind the two {@code TIMED_OUT} mutants of the 2026-09-07 run and
 * behind the false {@code KILLED} verdicts the following minions then produced (a mutant scored
 * detected because {@code WorkingDirectoryStaysCleanExtension.beforeEach} failed on the inherited
 * leak, not because any assertion observed it).
 * </p>
 *
 * <p>
 * A test that genuinely wants a download source injects its own
 * {@link CdiscValidate.DictionaryDownloads} through the six-argument overload; a test that wants
 * the production wiring asserts {@link CdiscValidate#httpDownloads()} directly, without running it.
 * ⚑ The Library seam this class used to route ({@code LibraryAccess}) went with the API-backed
 * Define-XML library provider (PLAN-define-ct-evaluation T1-8 a): the define run reads the metadata
 * store, and a test hands it one with {@code -ca}.
 * </p>
 */
final class OfflineCli
{

    /**
     * The denying seam. It fails the way an air-gapped machine does — an {@link IOException} per
     * type, which {@code installDictionaries} records as that type's warning and carries on with
     * the rest (D11 best-effort) — so the code path under test is the real one, minus the network.
     */
    static final CdiscValidate.DictionaryDownloads DENIED = aType ->
    {
        throw new IOException("dictionary downloads are denied in tests (type " + aType
                + "): inject a CdiscValidate.DictionaryDownloads if this case needs one");
    };

    private OfflineCli()
    {
    }

    /**
     * The denying pickle-archive seam — the {@code --seed-cache} counterpart of {@link #DENIED},
     * and needed for the same reason: a negated {@code seedCacheFromDir != null} turns a local seed
     * into a repository-archive download.
     */
    static final CdiscValidate.PickleArchives NO_ARCHIVE = (aRepo, aRef, aPath, aTemplate,
            aWorkDir) ->
    {
        throw new IOException("pickle-archive downloads are denied in tests (repo " + aRepo + ")");
    };

    /**
     * As {@code CdiscValidate.run(args, out, err)}, but with {@link #DENIED} downloads; the
     * codetables update is the production one (it reaches no network).
     */
    static int run(String[] aArgs, PrintStream aOut, PrintStream aErr) throws Exception
    {
        return run(aArgs, aOut, aErr, StoreCodetablesUpdate::update);
    }


    /**
     * As {@link #run(String[], PrintStream, PrintStream)}, with {@code aUpdates} as the
     * {@code --seed-codetables} seam (CTU-C6) — for a case that plays another program publishing
     * the store during the update.
     */
    static int run(String[] aArgs, PrintStream aOut, PrintStream aErr,
            CdiscValidate.CodetablesUpdates aUpdates)
        throws Exception
    {
        return CdiscValidate.run(aArgs, aOut, aErr, DENIED, NO_ARCHIVE, aUpdates);
    }


    /**
     * A seam that yields {@code aSource} for every type — for a case that wants a canned install.
     */
    static CdiscValidate.DictionaryDownloads always(DictionarySource aSource)
    {
        return aType -> aSource;
    }
}
