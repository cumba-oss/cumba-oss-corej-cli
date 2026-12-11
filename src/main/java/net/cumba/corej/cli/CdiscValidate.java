package net.cumba.corej.cli;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.StoreFormatException;
import net.cumba.cdisc.metadata.store.pickle.HttpArchivePickleSource;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.pickle.PickleSource;
import net.cumba.cdisc.metadata.store.seed.CdiscLibraryAccess;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.StoreCodetablesUpdate;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.cdisc.metadata.store.seed.StoreSeedReport;
import net.cumba.cdisc.metadata.store.seed.StoreSupplements;
import net.cumba.cdisc.metadata.store.seed.WebApiStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.codetable.CodetablesFromNewerReaderException;
import net.cumba.cdisc.metadata.store.standards.ProductKeyResolver;
import net.cumba.cdisc.metadata.store.standards.StoreCatalogue;
import net.cumba.corej.core.metadata.ConfiguredProductCatalogue;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.report.LibraryValidator;
import net.cumba.corej.core.report.ReportFormat;
import net.cumba.corej.core.report.ReportManager;
import net.cumba.corej.core.report.ReportSections;
import net.cumba.corej.core.report.ServiceReportManager;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.corej.core.run.DefineStoreBinding;
import net.cumba.corej.core.run.StudyValidationException;
import net.cumba.corej.core.run.StudyValidationParams;
import net.cumba.corej.core.run.StudyValidationResult;
import net.cumba.corej.core.run.StudyValidationService;
import net.cumba.corej.define.conformance.engine.DefineConformanceEngine;
import net.cumba.corej.define.conformance.engine.DefineConformanceInput;
import net.cumba.corej.define.conformance.engine.DefineConformanceReport;
import net.cumba.corej.define.conformance.engine.JsonReportWriter;
import net.cumba.corej.define.conformance.rule.DefineRulePackageManifest;
import net.cumba.corej.define.conformance.rule.DefineRuleSelectionException;
import net.cumba.corej.define.conformance.rule.RuleRepository;
import net.cumba.datatable.dictionary.convert.DictionaryConverter;
import net.cumba.datatable.dictionary.convert.DictionaryDirectoryResolver;
import net.cumba.datatable.dictionary.convert.DictionaryInstaller;
import net.cumba.datatable.dictionary.convert.DictionaryLicences;
import net.cumba.datatable.dictionary.convert.DictionarySource;
import net.cumba.datatable.dictionary.convert.HgncConverter;
import net.cumba.datatable.dictionary.convert.HttpDictionarySource;
import net.cumba.datatable.dictionary.convert.InstallReport;
import net.cumba.datatable.dictionary.convert.LocalDictionarySource;
import net.cumba.datatable.dictionary.convert.LoincConverter;
import net.cumba.datatable.dictionary.convert.MedDraConverter;
import net.cumba.datatable.dictionary.convert.MedRtConverter;
import net.cumba.datatable.dictionary.convert.NeoplasmConverter;
import net.cumba.datatable.dictionary.convert.SnomedConverter;
import net.cumba.datatable.dictionary.convert.UniiConverter;
import net.cumba.datatable.dictionary.convert.WhoDrugConverter;
import net.cumba.datatable.dictionary.house.HouseDictionaryReader;
import net.cumba.datatable.dictionary.house.ValueMapDictionary;
import net.cumba.datatable.io.Property;
import net.cumba.datatable.manager.IDataTableManager;
import net.cumba.datatable.manager.local.LocalDataTableManager;
import net.cumba.datatable.metadatacache.MetadataCacheLocator;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParseResult;

/**
 * Command-line entry point for running CDISC validation against a local study and writing a JSON
 * report compatible with the Python {@code core validate} command.
 *
 * <h2>Supported options</h2>
 *
 * <p>
 * The option names mirror the Python tool. Options not implemented by the Java engine are accepted
 * (and warned about) so that scripts written for the Python tool can be reused without
 * modification.
 * </p>
 *
 * <pre>
 * Required:
 *   -rp, --rules-package &lt;name&gt;           rule package short name (e.g. cdisc-sdtmig-3-4);
 *                                          comma-separated and/or repeatable. The package
 *                                          declares the CDISC Library standard it runs against.
 *
 * Data inputs (one of the following):
 *   -d,  --data &lt;path|URI&gt;                data library — directory, single file
 *                                          (.sas7bdat, .xpt, .xlsx, .json, .dsjc, .parquet, …),
 *                                          or remote URI (file://, ssh://, …). All members
 *                                          become validation targets. No define.xml search.
 *   -dxp,--define-xml-path &lt;file&gt;         define.xml. With -d: provides metadata enrichment
 *                                          (variable types, codelists, value-level
 *                                          conditions). Without -d: acts as the data library
 *                                          too (legacy fallback).
 *
 * Output:
 *   -o,  --output &lt;file&gt;                  output file (default CORE-Report-&lt;timestamp&gt;.json)
 *   -of, --output-format json|json-2|xlsx output format(s); repeatable/comma-separated (default json).
 *                                          The list is whatever report-writer modules are on the
 *                                          classpath; json-2 = combined-finding report
 *                                          (&lt;base&gt;.v2.json). The legacy alias json2 is still
 *                                          accepted for json-2.
 *   -mr, --max-report-rows &lt;n&gt;            per-sheet row cap for the xlsx report (default 10000; 0 = unlimited)
 *
 * Optional:
 *   -mp, --metadata-products &lt;p&gt;[,&lt;p&gt;...] ordered CDISC Library products consulted for
 *                                          metadata, highest precedence first (metadata only;
 *                                          rules stay on -s/-v). Default: the product implied
 *                                          by -s/-v.
 *   -uc, --use-case &lt;uc&gt;                  the run's use case, one code (e.g. INDH, PROD,
 *                                          NONCLIN): rules whose Scope.Use_Case names only
 *                                          other use cases are reported SKIPPED
 *   -ct, --controlled-terminology-package &lt;pkg&gt;
 *                                         CT package id, repeatable. Governs the dataset run AND
 *                                         -vx (an explicit list replaces the define's declared
 *                                         CT or, for the dataset run, failing that, the Trial
 *                                         Summary's); a named package the store lacks ABORTS
 *                                         the whole invocation
 *                                         (exit 2, no report of either kind)
 *   -dv, --define-version &lt;ver&gt;           Define-XML version (2-1, 2.0); selects the
 *                                         rule package, so a bogus value is an error
 *        --define-family &lt;family&gt;          REQUIRED for -vx: one or more families from the
 *                                         define corpus's packages.json (shipped: CDISC,
 *                                         PMDA); repeatable or comma-separated; no default
 *   -r,  --rules &lt;CORE-id&gt;                include only matching rule ids (repeatable)
 *   -er, --exclude-rules &lt;CORE-id&gt;        exclude matching rule ids (repeatable)
 *   -ds, --dataset &lt;name&gt;[,&lt;name&gt;...]      validate only these library members; the rest are
 *                                          registered as lazy references for cross-dataset rules
 *                                          (repeatable; values may be comma-separated)
 *        --dataset-domain &lt;NAME&gt;=&lt;DOMAIN&gt;   the CDISC domain of a dataset whose name is not its
 *                                          domain code and that has no DOMAIN column (a CDASH
 *                                          export AE_EXPORT=AE); repeatable. A DOMAIN column and
 *                                          a Define-XML declaration win over it.
 *                                          Forwarded with --remote (the server must list it
 *                                          in /api/info capabilities).
 *        --cdash-scenario &lt;NAME&gt;=&lt;DOMAIN&gt;:&lt;SCENARIO&gt;  the CDASHIG scenario a dataset was
 *                                          collected in (split at the first ':'; the scenario
 *                                          name exactly as the store spells it); repeatable. A
 *                                          scenario the run's CDASHIG lacks, or a domain other
 *                                          than the dataset's, aborts (exit 2).
 *                                          Forwarded with --remote (the server must list it
 *                                          in /api/info capabilities).
 *        --date-unknown-token &lt;PART&gt;=&lt;TOKEN&gt;[,...]  the run's tokens for an unknown day, month
 *                                          or year of a collected date read with format=
 *                                          (PART is day, month or year); repeatable, each
 *                                          replacing that part's defaults (day UN,UNK; month
 *                                          UN,UNK; year UNK,UNKN).
 *                                          Forwarded with --remote (the server must list it
 *                                          in /api/info capabilities).
 *        --date-month-names &lt;NAME&gt;,...  the study's 12 local-language month names, January
 *                                          first, read beside the English abbreviations by a
 *                                          collected date read with format= and by
 *                                          date_from_parts; repeatable, one table each. A table
 *                                          of another size, or a name naming two months, aborts
 *                                          (exit 2).
 *                                          Forwarded with --remote (the server must list it
 *                                          in /api/info capabilities).
 *        --date-layout &lt;LAYOUT&gt;           a collected-date layout the study declares (DD, MM
 *                                          or MON, YYYY in any order between two of - / .,
 *                                          e.g. DD.MM.YYYY), read beside DD-MON-YYYY;
 *                                          repeatable. A value two layouts read as two dates is
 *                                          unreadable.
 *                                          Forwarded with --remote (the server must list it
 *                                          in /api/info capabilities).
 *   -rd, --reference-data &lt;path&gt;          additional reference library (a directory with a
 *                                          define.xml or a define.xml file directly). Members
 *                                          are visible to cross-dataset rules but never
 *                                          validated as targets. Repeatable. Use this to provide
 *                                          SDTM data when validating ADaM. In --remote mode the
 *                                          members are uploaded and translated into a
 *                                          datasetFilter complement; combined with -ds the
 *                                          filter is -ds MINUS -rd (-rd always wins). A -rd
 *                                          pointing straight at a define.xml file is rejected
 *                                          remotely — the href closure is not resolved there.
 *   -t,  --threads &lt;n&gt;                    rule worker threads per dataset (default 1; max =
 *                                          available CPU cores). Values &lt; 1 error out.
 *   -ca, --cache &lt;file&gt;                   the unified metadata store zip
 *
 * External dictionaries (PLAN-dictionary-seeder Phase 6b):
 *        --dictionaries-dir &lt;dir&gt;         installed-dictionary store root (default:
 *                                          COREJ_DICTIONARIES_DIR env, corej.dictionariesDir
 *                                          sysprop, then ./dictionaries)
 *        --&lt;type&gt;-version &lt;v&gt;             bind an installed dictionary version for the run
 *                                          (meddra/whodrug/loinc/medrt/unii/neoplasm/hgnc; SNOMED
 *                                          uses --snomed-version-select). Precedence: option,
 *                                          then define.xml ExternalCodeList Version, then the
 *                                          store's selected-versions.json; strictly no
 *                                          substitution — an uninstalled version SKIPs.
 *        --install-dictionaries           install dictionaries into the store, then exit.
 *                                          With no input options, downloads the four
 *                                          credential-free ones (MED-RT and neoplasm from NCI
 *                                          EVS, UNII from precisionFDA, HGNC from genenames.org)
 *                                          — as does a bare --medrt / --unii / --neoplasm /
 *                                          --hgnc. Local vendor distributions: --meddra
 *                                          --whodrug --loinc --medrt --unii --snomed --neoplasm
 *                                          --hgnc, each taking a
 *                                          directory; --set-default rebinds an existing
 *                                          selection, also to a version already installed,
 *                                          --skip-installed leaves an
 *                                          already-installed type/version untouched
 *                                          (idempotent re-runs), --dry-run writes nothing. Outside
 *                                          install mode the input options stay
 *                                          accepted-but-ignored (Python-CLI compatibility).
 *
 * CDISC codetables (PLAN-corej-engine-sdtm-increment-gaps G-350):
 *        --codetables-dir &lt;dir&gt;          with a --seed-cache* mode: the folder holding the
 *                                          user's CDISC codetable mapping files, read into the
 *                                          store's codetables part (default:
 *                                          COREJ_CODETABLES_DIR env, corej.codetablesDir
 *                                          sysprop, else none: the existing store's codetables
 *                                          are carried forward, --seed-overwrite drops them)
 *        --seed-codetables                the codetables-only update
 *                                          (PLAN-feature-corej-cli-codetables-update): the
 *                                          folder above (required) replaces the codetables of
 *                                          the EXISTING store; nothing else changes, no source
 *                                          is read. --seed-dry-run applies; --seed-overwrite and
 *                                          --remote are usage errors; no store, or one holding
 *                                          no metadata, exits 1 (seed one first).
 *
 * Java-only extras:
 *        --rules-dir &lt;dir&gt;                rules directory (default ./rules; also COREJ_RULES_DIR env / corej.rules.dir sysprop)
 *        --rules-file &lt;file&gt;              extra rule package file to load (repeatable)
 *        --runtime-report &lt;file&gt;          CSV with per-(dataset, rule) runtime
 *                                         (default: &lt;output&gt;.runtime.csv). Columns:
 *                                         domain,fileName,rowCount,columnCount,coreId,
 *                                         elapsedMs,status,violationCount
 * </pre>
 *
 * <h2>System properties</h2>
 * <ul>
 * <li>{@code -Dcorej.studyAnchorPass=false} — routes {@code Sensitivity: "Study"} rules back
 * through the per-dataset path and the cross-dataset collapse instead of executing them once
 * against the study anchor. Same verdicts either way; a diagnostic safety valve. Note the
 * per-dataset path cannot report a study rule when the submission has no analysable datasets.</li>
 * <li>{@code -Dcorej.exprCache.disabled=true} — disables the per-dataset expression-result
 * cache.</li>
 * <li>{@code -Dcorej.degradedDefineFallback=true} — <b>opt-in, default off (Fix #369).</b> When the
 * CDISC Library product fetch fails — most often an expired or absent subscription key, i.e. an
 * ordinary HTTP 401 rather than an outage — every rule that consults the Library reports
 * {@code SKIPPED} by default, because a rule that states it checks the Library has not done so if
 * the source was not the Library. This property permits the study's Define-XML to stand in:
 * whatever the define can actually answer is then answered from the sponsor's own declarations, and
 * whatever it cannot ({@code domain_is_custom}, the SDTM-Model arms, and any operand the define
 * does not carry) still skips. There is no per-arm allow-list — an arm the define cannot serve
 * returns nothing and skips on that basis. ⚠ The substitution engages only when the study metadata
 * really is Define-XML backed; a data-derived fallback is never admitted under it. The run records
 * which basis was used once, in {@code Conformance_Details.Library_Metadata_Basis}.</li>
 * </ul>
 *
 * <h2>Runtime CSV schema</h2> The per-rule runtime CSV carries <b>8</b> columns. A redundant
 * {@code ruleId} column was removed: it repeated {@code coreId} for every corpus rule and was blank
 * or a deterministic function of {@code coreId} otherwise. Consumers parsing the file <b>by column
 * index</b> must be updated; stored {@code *.runtime.csv} files written by earlier versions still
 * carry the old 9-column header.
 *
 * <h2>Authentication</h2> A CDISC Library API key ({@code CDISC_API_KEY} environment variable,
 * falling back to the {@code cdisc.library.api.key} system property) is needed for
 * {@code --seed-cache-from-api} ONLY. Validation — the dataset run and the Define-XML conformance
 * run ({@code -vx}) alike, its {@code Requires: library} and {@code Requires: ct} rules included —
 * reads the unified metadata store ({@code -ca}, {@code CDISC_METADATA_STORE},
 * {@code cdisc.metadata.store}, else the seeded default) and never the live API; without a store
 * the store-dependent rules SKIP, named on the "CT basis:" / "Library basis:" stderr lines.
 */
@lombok.CustomLog
public final class CdiscValidate
{

    /**
     * The report-writer registry. Every {@code --output-format} decision — the parser's allowlist,
     * the usage banner, the file suffix and the write itself — reads from this and nothing else, so
     * the set of formats this CLI offers is exactly the set of report-writer modules on its
     * classpath (Fix #224).
     */
    private static final ReportManager REPORT_MANAGER = ServiceReportManager.getInstance();

    /** JDK logging: the CLI's logging.properties configures the JUL root. */
    private static final System.Logger LOG = System.getLogger(CdiscValidate.class.getName());

    /** The data browser's per-user application directory, the home of the default store. */
    private static final String APP_DIR_NAME = ".cumbaDataBrowser";

    /** The default store's file name in {@link #APP_DIR_NAME}. */
    private static final String APP_STORE_FILE_NAME = "metadata-cache.zip";

    /**
     * The suffix of this surface's staging file beside the target,
     * {@code <store>.<digits>.staging}: the separator after the store's name keeps one store's
     * sweep off another's whose name only extends it ({@code cache5} and {@code cache51};
     * RV-SEEDFIX M1).
     */
    private static final String STAGING_SUFFIX = ".staging";

    /**
     * The suffix of the lock file a live run holds beside its staging file for the whole run
     * ({@code <staging>.lock}; RV-SEEDFIX M1): the sweep leaves every staging file whose lock is
     * held.
     */
    private static final String STAGING_LOCK_SUFFIX = ".lock";

    /**
     * What follows the target's name in this surface's staging files: the staging file, the
     * seeder's own temporary file beside it ({@code <staging><digits>.seeding}) and its lock; group
     * 1 is the staging file's number.
     */
    private static final String STAGING_TAIL = "\\.(\\d+)\\.staging(?:\\d+\\.seeding|\\.lock)?";

    /**
     * How old a staging set's LOCK file must be before a later run may sweep the set, its lock free
     * (RV-SEEDFOLD-confirm L-a, L-d). Judged by the lock file, which each run creates fresh and
     * never copies: on Windows the baseline copy keeps the store's own mtime (CopyFileEx), so the
     * staging file can look as old as the store while its run is live. A free lock proves the run
     * dead where the file system shares its locks; the hour is the margin for one that does not
     * (host-local locks: NFS {@code local_lock}, an SMB share with locking off), where a free lock
     * proves nothing about another host. ⚠ The trade-off: on such a share a run on another host
     * that takes longer than an hour can lose its staging files to a sweep (a seed takes minutes).
     */
    private static final java.time.Duration LOCKED_STALE_AFTER = java.time.Duration.ofHours(1);

    /**
     * How old every file of a staging set WITHOUT a lock file must be before a later run may sweep
     * it (RV-SEEDFIX M1): a run between creating its staging file and its lock (the staging file is
     * fresh then), or a leftover whose lock is gone. No seed runs this long.
     */
    private static final java.time.Duration UNLOCKED_STALE_AFTER = java.time.Duration.ofHours(24);

    /** The xlsx writer's declared per-sheet row cap; the option {@code -mr} feeds. */
    private static final String MAX_ROWS_PER_SHEET = "maxRowsPerSheet";

    /**
     * The report header key of the G-350 V3 note (PLAN-corej-engine-sdtm-increment-gaps): present
     * only when a codetable rule SKIPPED because the store's codetables are not seeded, outdated or
     * hold no edition in force; the CLI prints it as the run-time {@code Codetables:} line.
     */
    static final String CODETABLES_KEY = "Codetables";

    /** The stderr prefix of the run-time codetables line (local and remote alike). */
    static final String CODETABLES_LINE_PREFIX = "Codetables: ";

    /** Per-poll long-poll window for {@code --remote} status (server caps this at 60s). */
    private static final int REMOTE_POLL_SECONDS = 30;

    /**
     * The dictionary types the installer can download without credentials (Phase 7a). Everything
     * else — LOINC (free account), SNOMED, MedDRA, WHODrug (licensed distributions) — installs from
     * a local path only. Ordered, so a no-input install run is deterministic.
     */
    private static final List<String> DOWNLOADABLE_TYPES = List.of("medrt", "unii", "neoplasm",
            "hgnc");

    /** System property overriding the NCI EVS base URL for dictionary downloads. */
    private static final String SP_EVS_BASE_URL = "corej.dictionaries.evsBaseUrl";

    /** System property overriding the precisionFDA UNII archive URL for dictionary downloads. */
    private static final String SP_UNII_ARCHIVE_URL = "corej.dictionaries.uniiArchiveUrl";

    /** System property overriding the genenames.org HGNC complete-set URL (G-355). */
    private static final String SP_HGNC_URL = "corej.dictionaries.hgncUrl";

    /**
     * Environment variable naming the CDISC codetables folder a seed run reads (G-350; second in
     * the {@code --codetables-dir} precedence, the {@code COREJ_DICTIONARIES_DIR} pattern).
     */
    static final String ENV_CODETABLES_DIR = "COREJ_CODETABLES_DIR";

    /** System property naming the CDISC codetables folder (third in the precedence). */
    static final String SP_CODETABLES_DIR = "corej.codetablesDir";

    /**
     * The dictionary <b>download</b> seam — package-visible so a test can hand the installer a
     * canned or a deliberately-failing source instead of letting it reach the public internet.
     *
     * <p>
     * ⚠ This is not a convenience. {@code installTargetDir} ends at the CWD-relative
     * {@code ./dictionaries} (D4's documented last tier, and the shipped bundle's layout), so a
     * <em>single</em> flipped guard — the negated {@code if (args.installDictionaries)} in
     * {@link #run(Args, PrintStream)} — sends an ordinary validate run down the credential-free
     * download path. With a live {@link #httpDownloads()} that run makes real requests to NCI EVS
     * and precisionFDA: it takes minutes, it is killed by the mutation-testing timeout mid-write,
     * and its half-written store becomes the next JVM's ambient state. Behind this seam the same
     * mutant completes in milliseconds and is reported honestly.
     * </p>
     */
    interface DictionaryDownloads
    {

        /**
         * Resolves the download source for one dictionary type.
         *
         * @param aType
         *            one of {@link #DOWNLOADABLE_TYPES}.
         * @return the source to install that dictionary from.
         * @throws IOException
         *             if the source cannot be reached or built.
         */
        DictionarySource forType(String aType) throws IOException;
    }


    /**
     * Where a {@code --seed-cache} run fetches the Python engine's pickle archive from. The same
     * seam as {@link DictionaryDownloads}, for the same reason and against the same mutant shape:
     * negating {@code if (aArgs.seedCacheFromDir != null)} in {@link #buildPickleSource} sends a
     * local-directory seed down the <b>archive-download</b> path, and with the production binding
     * that mutant fetches a repository archive over HTTP — minutes per minion, killed by the
     * mutation-testing timeout, scored {@code TIMED_OUT} with no test having observed anything.
     */
    interface PickleArchives
    {

        PickleSource forRepo(String aRepo, @Nullable String aRef, String aRepoPath,
                @Nullable String aArchiveUrlTemplate, @Nullable Path aWorkDir)
            throws IOException;
    }


    /**
     * How {@code --install-dictionaries} builds its {@link DictionaryInstaller} (F66, a test seam
     * like {@link DictionaryDownloads}). Production is {@code DictionaryInstaller::new}. A test
     * hands one that installs somewhere else, so the D3 post-install check meets a report entry
     * with no file behind it — the collaborator defect that check guards against, which the real
     * installer never commits.
     */
    @FunctionalInterface
    interface DictionaryInstallers
    {

        /**
         * Builds the installer for one {@code --install-dictionaries} run.
         *
         * @param aTarget
         *            the store root the run installs into.
         * @param aDryRun
         *            {@code --dry-run}: report, write nothing.
         * @param aSkipInstalled
         *            {@code --skip-installed}: leave an installed version alone.
         * @return the installer.
         */
        DictionaryInstaller create(Path aTarget, boolean aDryRun, boolean aSkipInstalled);
    }


    /**
     * How {@code --seed-codetables} updates the staged store
     * (PLAN-feature-corej-cli-codetables-update CTU-C6): {@link StoreCodetablesUpdate#update}'s
     * shape. Production is {@code StoreCodetablesUpdate::update}, bound in
     * {@link #run(String[], PrintStream, PrintStream)}. A test hands one that plays another program
     * publishing the store while the update runs — after the run read the target's state — so the
     * refused publication (SL-C14) is observed on this mode's own path.
     */
    @FunctionalInterface
    interface CodetablesUpdates
    {

        /**
         * Updates the codetables of {@code aStore} from {@code aCodetablesDir} into
         * {@code aTarget}, as {@link StoreCodetablesUpdate#update} does.
         *
         * @param aStore
         *            the store to read.
         * @param aTarget
         *            the store file to write.
         * @param aCodetablesDir
         *            the codetables folder.
         * @param aDryRun
         *            read and report only.
         * @return the update's report.
         * @throws IOException
         *             when the update is refused or fails.
         */
        StoreSeedReport update(Path aStore, Path aTarget, Path aCodetablesDir, boolean aDryRun)
            throws IOException;
    }

    /** The download seam in force for this invocation; never {@code null}. */
    private final DictionaryDownloads downloads;

    /** The pickle-archive seam in force for this invocation; never {@code null}. */
    private final PickleArchives archives;

    /** The installer factory in force for this invocation; never {@code null}. */
    private final DictionaryInstallers installers;

    /** The codetables-update seam in force for this invocation; never {@code null}. */
    private final CodetablesUpdates codetablesUpdates;

    /**
     * The only constructor: every outbound channel this CLI has is supplied by the caller. The
     * production bindings ({@link #httpDownloads()}, {@link #httpArchives()},
     * {@code StoreCodetablesUpdate::update}) are chosen one level up, in
     * {@link #run(String[], PrintStream, PrintStream)}. ⚑ The CDISC Library seam this class used to
     * carry ({@code LibraryAccess}) went with the API-backed Define-XML library provider
     * (PLAN-define-ct-evaluation T1-8 a): the define run reads the metadata store, like the dataset
     * run, so no channel is left that needs a Library API key at validation time. The installer
     * factory is no outbound channel: {@code run} always binds {@code DictionaryInstaller::new},
     * and only a test hands another ({@link DictionaryInstallers}).
     *
     * <p>
     * ⚠ The no-arg, one-arg and two-arg constructors this class used to carry were deleted in round
     * 4: each existed only to fill in a production seam, none had a caller, and the no-arg one's
     * "Production binding" javadoc described a wiring nothing performed.
     * </p>
     */
    CdiscValidate(DictionaryDownloads aDownloads, PickleArchives aArchives,
            DictionaryInstallers aInstallers, CodetablesUpdates aCodetablesUpdates)
    {
        downloads = aDownloads;
        archives = aArchives;
        installers = aInstallers;
        codetablesUpdates = aCodetablesUpdates;
    }


    /** The production {@link PickleArchives}: a real HTTP fetch of the repository archive. */
    static PickleArchives httpArchives()
    {
        return (aRepo, aRef, aRepoPath, aTemplate, aWorkDir) -> new HttpArchivePickleSource(aRepo,
                aRef, aRepoPath, aTemplate, aWorkDir);
    }


    /**
     * Command-line entry point: {@link #mainExitCode(String[])}, then terminates the JVM with the
     * exit code it returns.
     *
     * @param args
     *            the command-line options.
     * @throws Exception
     *             when the run fails with an exception the CLI does not map to an exit code.
     */
    public static void main(String[] args) throws Exception
    {
        System.exit(mainExitCode(args));
    }


    /**
     * Everything {@link #main(String[])} does except {@code System.exit} (F65, a test seam: JDK 25
     * has no in-JVM way to trap an exit). Publishes the application's default store first
     * ({@link #publishApplicationDefaults(String)}), then loads {@code /logging.properties} from
     * the classpath when present (a read failure only prints a warning to stderr), then runs the
     * CLI on {@code System.out} / {@code System.err} with the production download bindings.
     *
     * @param args
     *            the command-line options.
     * @return the process exit code {@link #run(String[], PrintStream, PrintStream)} returns.
     * @throws Exception
     *             when the run fails with an exception the CLI does not map to an exit code.
     */
    static int mainExitCode(String[] args) throws Exception
    {
        // PLAN-feature-profile-directory 2.4 (PD-Q4): the library input first, so every path that
        // reaches the store resolution sees it
        publishApplicationDefaults(System.getProperty("user.home"));
        // The dataviewer's net.cumba.license.LicenseGate call was stripped on copy: OSS
        // distribution, no licence gate.
        loadLoggingConfiguration(CdiscValidate.class.getResourceAsStream("/logging.properties"),
                System.err);
        return run(args, System.out, System.err);
    }


    /**
     * Fix #58 — load the CLI's logging configuration before any logger fires, so users get readable
     * "LEVEL: message" output on stderr by default. If the resource is absent (e.g. CdiscValidate
     * run outside its packaged module), JUL's built-in defaults take over — non-fatal, and so is a
     * configuration that cannot be read: one warning line, and the run goes on. Takes the stream,
     * rather than looking it up, so a test can hand it one that fails.
     *
     * @param aConfig
     *            the configuration to read, closed here; {@code null} when there is none.
     * @param aErr
     *            the stream for the warning.
     */
    static void loadLoggingConfiguration(@Nullable InputStream aConfig, PrintStream aErr)
    {
        try (InputStream in = aConfig)
        {
            if (in != null)
            {
                java.util.logging.LogManager.getLogManager().readConfiguration(in);
            }
        }
        catch (IOException e)
        {
            aErr.println("Warning: failed to load logging.properties: " + e.getMessage());
        }
    }


    /**
     * The manager a validation run loads its data through: dictionary formats switched off
     * (PLAN-dictionary-backed-formats, owner ruling OQ3 (a), 2026-10-10). The engine reads the
     * dictionaries itself and reads no format, so resolving them at load would only parse every
     * dictionary the define binds a second time, on every run.
     *
     * @return a new local manager with dictionary formats switched off.
     */
    static LocalDataTableManager validationManager()
    {
        return new LocalDataTableManager(false);
    }


    /**
     * <b>The binding {@link #main(String[])} uses</b>, and the shipped binary's exit-code contract:
     * same behaviour as {@code main} but writing to the supplied streams and <em>returning</em> the
     * process exit code instead of calling {@link System#exit(int)}. Every outbound channel gets
     * its production binding here.
     *
     * <p>
     * ⚠ This return value is load-bearing and must stay asserted for a NON-zero code — see
     * {@code CdiscValidateHelpersTest.run_threeArgOverload_propagatesANonZeroExitCode}. While the
     * only case reaching this line was a {@code -h} run asserting {@code 0}, replacing the
     * delegation with {@code run(…); return 0;} left the whole suite green and made every failure
     * mode of the shipped CLI — bad option, failed install, missing data directory — exit 0.
     * </p>
     *
     * <p>
     * The four-argument and five-argument overloads that used to sit between this method and the
     * one below were deleted in round 4: they had no caller, they were each documented "entry point
     * for tests" while no test used them, and their own delegating returns carried the same
     * unasserted mutant. Tests that need a seam pass all three, through {@code OfflineCli}.
     * </p>
     */
    static int run(String[] args, PrintStream out, PrintStream err) throws Exception
    {
        return run(args, out, err, httpDownloads(), httpArchives(), StoreCodetablesUpdate::update);
    }


    /**
     * Entry point for tests that control every outbound channel this CLI has, and the
     * codetables-update seam (CTU-C6).
     */
    static int run(String[] args, PrintStream out, PrintStream err, DictionaryDownloads aDownloads,
            PickleArchives aArchives, CodetablesUpdates aCodetablesUpdates)
        throws Exception
    {
        Args parsed;
        try
        {
            parsed = Args.parse(args, err);
        }
        catch (UsageException e)
        {
            // Usage error — print to stderr regardless of log config so it's always visible.
            err.println("Error: " + e.getMessage());
            printUsage(err);
            return 2;
        }

        if (parsed.help)
        {
            printUsage(out);
            return 0;
        }

        RemoteConfig remote;
        try
        {
            remote = RemoteConfig.resolve(parsed);
        }
        catch (IllegalArgumentException e)
        {
            err.println("Error: " + e.getMessage());
            return 2;
        }
        if (remote.isRemote())
        {
            if (parsed.installDictionaries)
            {
                // A local maintenance mode cannot run against a remote service: silently
                // proceeding would upload nothing and install nothing, while looking accepted.
                err.println("Error: --install-dictionaries is a local maintenance mode and "
                        + "cannot be combined with --remote. Run it without --remote (on the "
                        + "machine whose store you want to fill).");
                return 2;
            }
            if (parsed.seedCodetables)
            {
                // CTU-C4: a server's store is its administrator's; this mode writes a LOCAL store.
                err.println("Error: --seed-codetables is a local maintenance mode and cannot be "
                        + "combined with --remote. Run it without --remote, on the machine whose "
                        + "store you want to update.");
                return 2;
            }
            return runRemote(parsed, remote, err);
        }

        try
        {
            // The app-default store — and, for the property's other readers (ProductKeyResolver's
            // catalogue lookup, --seed-cache), -ca too — reaches the engine through
            // cdisc.metadata.store. ⚠ That property is the LOWEST tier of
            // StoreMetadataProviderFactory.resolveConfiguredFile, so it cannot carry an explicit
            // -ca past an ambient CDISC_METADATA_STORE: toParams puts -ca on the params channel
            // (StudyValidationParams.metadataStore) for that. Restored afterwards so in-JVM
            // callers (tests foremost) see no global drift.
            // D3 for the store itself (review round 1, L5): a store NAMED with -ca that does not
            // exist aborts, naming the file — never a silent "no metadata store is configured".
            // --seed-cache is the one mode whose -ca may not exist yet (it is the seed target).
            // --install-dictionaries never reads the store either (review round 2, L3).
            // --seed-codetables says itself that there is no store to update (exit 1, CTU-C2).
            boolean seeding = parsed.seedCache != null || parsed.seedCacheFromDir != null
                    || parsed.seedCacheFromApi || parsed.seedCodetables;
            if (parsed.cache != null && !parsed.cache.isBlank() && !seeding
                    && !parsed.installDictionaries && !Files.isRegularFile(Path.of(parsed.cache)))
            {
                Path named = Path.of(parsed.cache).toAbsolutePath();
                err.println("Error: the metadata store given by -ca "
                        + (Files.isDirectory(named) ? "is not a file: " : "does not exist: ")
                        + named + ". Seed one there with --seed-cache, or name an existing store.");
                return 2;
            }
            Runnable restoreStore = applyMetadataStoreConfiguration(parsed.cache);
            try
            {
                return new CdiscValidate(aDownloads, aArchives, DictionaryInstaller::new,
                        aCodetablesUpdates).run(parsed, err);
            }
            finally
            {
                restoreStore.run();
            }
        }
        catch (UsageException e)
        {
            // A usage error raised during execution (e.g. an unresolvable --define-rules-dir) —
            // print it and exit 2, consistent with parse-time usage errors above.
            err.println("Error: " + e.getMessage());
            return 2;
        }
    }


    /**
     * Maps the library input of the metadata store's default tier onto this application's path
     * (PLAN-feature-profile-directory 2.4, PD-Q4: the CLI keeps today's path and knows no profile):
     * publishes {@code cdisc.metadata.store.default} as
     * {@code <home>/.cumbaDataBrowser/metadata-cache.zip} unless it is already set (non-blank). The
     * libraries name no application directory (that plan's rule (A)); only this tier is published,
     * never the engine's {@code cdisc.metadata.store}. Dictionary formats are off in this CLI
     * ({@code LocalDataTableManager(false)}), so it maps no dictionaries input.
     *
     * @param aUserHome
     *            the {@code user.home} value; absent or not a usable path, the working directory
     *            stands in (logged), as the former library default did.
     */
    static void publishApplicationDefaults(@Nullable String aUserHome)
    {
        String current = System.getProperty(MetadataCacheLocator.SP_METADATA_STORE_DEFAULT);
        if (current == null || current.isBlank())
        {
            System.setProperty(MetadataCacheLocator.SP_METADATA_STORE_DEFAULT,
                    applicationDirectory(aUserHome).resolve(APP_STORE_FILE_NAME).toString());
        }
    }


    /**
     * The data browser's per-user application directory under {@code aUserHome}, the directory the
     * CLI's default store has always lived in.
     *
     * @param aUserHome
     *            the {@code user.home} value, or {@code null}.
     * @return {@code <home>/.cumbaDataBrowser}; under the working directory when the home is absent
     *         or not a usable path (logged).
     */
    static Path applicationDirectory(@Nullable String aUserHome)
    {
        String home = aUserHome == null ? "." : aUserHome;
        Path base;
        try
        {
            base = Path.of(home);
        }
        catch (InvalidPathException ex)
        {
            LOG.log(System.Logger.Level.WARNING, "Ignoring unusable user.home \"" + home + "\": "
                    + ex.getMessage() + " Falling back to the working directory.");
            base = Path.of(".");
        }
        return base.resolve(APP_DIR_NAME);
    }


    /**
     * Publishes the store the run should use into {@code cdisc.metadata.store}: an explicit
     * {@code -ca} wins over the application default here; otherwise, when neither the engine's
     * environment variable nor the system property is set, the application default (the store's
     * default tier, {@code cdisc.metadata.store.default}, which {@link #mainExitCode(String[])}
     * maps onto {@code ~/.cumbaDataBrowser/metadata-cache.zip}) is published — if it actually
     * exists — so a store seeded at the default location is found with zero configuration. An
     * explicit configuration is never overridden.
     *
     * <p>
     * ⚠⚠ This is <b>not</b> what makes {@code -ca} beat an ambient {@code CDISC_METADATA_STORE}
     * (review finding F2): the system property is the <em>lowest</em> tier of
     * {@code StoreMetadataProviderFactory.resolveConfiguredFile}, below that environment variable.
     * The validation run gets {@code -ca} on the explicit tier from
     * {@link #toParams(Args, IDataTableManager, LibraryValidator.RuntimeListener)}. What still
     * needs this publication is everything that reads the property directly and has no params of
     * its own — {@code ProductKeyResolver}'s catalogue lookup in {@link #resolveMetadataProducts}
     * and {@link #seedCache} — plus the zero-configuration app default, which has no other channel
     * at all. So the two are additive; do not delete either.
     *
     * @param aExplicitStore
     *            the {@code -ca} value, or {@code null}.
     * @return the restore action undoing whatever this published; a no-op when nothing was.
     */
    private static Runnable applyMetadataStoreConfiguration(@Nullable String aExplicitStore)
    {
        String key = StoreMetadataProviderFactory.STORE_PROPERTY;
        String target = null;
        if (aExplicitStore != null && !aExplicitStore.isBlank())
        {
            target = Path.of(aExplicitStore).toAbsolutePath().toString();
        }
        else if (MetadataCacheLocator.configuredStore() == null)
        {
            Path fallback = MetadataCacheLocator.configuredDefaultStore().orElse(null);
            if (fallback != null && Files.isRegularFile(fallback))
            {
                target = fallback.toString();
            }
        }
        if (target == null)
        {
            return () ->
            {
                // Nothing was published; nothing to restore.
            };
        }
        String previous = System.getProperty(key);
        System.setProperty(key, target);
        return previous == null ? () -> System.clearProperty(key)
                : () -> System.setProperty(key, previous);
    }


    /**
     * Drives a remote REST service instead of running the engine in-process: create a session,
     * upload the local data / define.xml / rules file, start a check, poll to completion, and write
     * the returned report to {@code -o}. Invocation-compatible with local mode (same options).
     */
    private static int runRemote(Args args, RemoteConfig remote, PrintStream err)
    {
        if (args.data != null && isUriLibrary(args.data))
        {
            err.println("Error: --remote requires a local --data path (file or directory), "
                    + "not a URI. The server reads the uploaded files.");
            return 2;
        }
        // PLAN-feature-remote-collected-date-convention P4: --dataset-domain, --cdash-scenario
        // and the three collected-date flags are forwarded (buildRemoteRequest), after the
        // server's /api/info has said it reads each of them (CDC-D1, below); a malformed
        // declaration never gets here — Args.parse refuses it before any request
        if (args.outputFormats.stream().anyMatch("xlsx"::equalsIgnoreCase))
        {
            // The remote client fetches the JSON report (v1) / v2 report verbatim; it does not
            // negotiate the server's xlsx rendering, so xlsx is local-mode only. Reject it here
            // rather than write JSON bytes into a .xlsx file.
            err.println("Error: --output-format xlsx is not supported in --remote mode "
                    + "(use local mode for the Excel report).");
            return 2;
        }
        // RV-O13-M-A L2: the server refuses a blank or repeated ctPackages id with a 400 - but
        // only after every upload; refused here, before any request (a local run keeps
        // accepting a repeat: the engine reads the list as a set)
        String ctRefusal = remoteCtRefusal(args.controlledTerminologyPackages);
        if (ctRefusal != null)
        {
            err.println("Error: " + ctRefusal);
            return 2;
        }
        // PLAN-feature-rest-report-surface RS1c (call C10): -ct is forwarded as the request's
        // ctPackages (buildRemoteRequest), after the server's /api/info has said it reads it
        // (declaredCapabilities); only the store (-ca) stays the server's own configuration
        if (args.cache != null)
        {
            err.println("Note: -ca is server-side configuration in --remote mode and is ignored "
                    + "by the client.");
        }
        // -rd is translated into a COMPLEMENT datasetFilter (see planReferenceData). Resolved
        // before the session is created so a bad -rd aborts without uploading anything.
        ReferenceDataPlan referencePlan = null;
        if (!args.referenceData.isEmpty())
        {
            referencePlan = planReferenceData(args, err, FILES_LIST);
            if (referencePlan == null)
            {
                return 2;
            }
            err.println("Note: -rd / --reference-data is translated into a datasetFilter "
                    + "complement in --remote mode: the reference members are uploaded into the "
                    + "session and every member NOT named by -rd is validated. With -ds / "
                    + "--dataset the filter is -ds MINUS -rd — -rd always wins.");
        }
        if (args.validateXml)
        {
            err.println("Note: -vx / --validate-xml (Define-XML conformance) is a local-mode "
                    + "feature and is ignored in --remote mode.");
        }
        // PLAN-report-conformance-fields review M1 (the sweep it asked for): the remaining
        // options that only mean something to a LOCAL engine, each said so instead of dropped.
        if (args.rulesDir != null)
        {
            err.println("Note: --rules-dir names a local rules directory; in --remote mode the "
                    + "server's own rules are used and it is ignored (upload extra rules with "
                    + "--rules-file).");
        }
        if (args.runtimeReport != null)
        {
            err.println("Note: --runtime-report (the per-rule runtime CSV) is written by a local "
                    + "run only and is ignored in --remote mode.");
        }
        if (args.dictionariesDir != null || !args.dictionaryVersions().isEmpty())
        {
            err.println("Note: --dictionaries-dir and the --<dictionary>-version options are "
                    + "server-side configuration in --remote mode and are ignored by the client.");
        }

        // runRemote is only reached after RemoteConfig.isRemote() (baseUrl != null) in run(...).
        String baseUrl = java.util.Objects.requireNonNull(remote.baseUrl(),
                "baseUrl is non-null when isRemote() is true");
        RemoteValidationClient client = new RemoteValidationClient(baseUrl, remote.authHeader(),
                remote.timeouts());
        try
        {
            // CDC-D1: a server that would ignore a declared key would run the check undeclared,
            // silently — so a declared run asks /api/info first and is refused, before any
            // upload, by a server that does not list every key it needs. CDC-D2: an undeclared
            // run makes no probe at all.
            Map<String, String> needed = declaredCapabilities(args);
            if (!needed.isEmpty())
            {
                String refusal = capabilityRefusal(baseUrl, client.serverInfo(), needed);
                if (refusal != null)
                {
                    err.println("Error: " + refusal);
                    return 2;
                }
            }
            String sessionId = client.createSession();
            LOGGER.log(System.Logger.Level.INFO, "Remote session created: {0}", sessionId);

            if (!uploadData(client, sessionId, args, err))
            {
                return 2;
            }
            List<String> datasetFilter = new ArrayList<>(args.datasets);
            if (referencePlan != null)
            {
                for (Path referenceMember : referencePlan.uploads())
                {
                    client.uploadFile(sessionId, referenceMember, fileName(referenceMember));
                }
                datasetFilter = referencePlan.datasetFilter();
            }
            String defineXmlFilename = uploadNamed(client, sessionId, args.defineXmlPath, err,
                    "define.xml");
            if (args.defineXmlPath != null && defineXmlFilename == null)
            {
                return 2;
            }
            List<String> rulesFilenames = new ArrayList<>();
            for (String rulesFile : args.rulesFiles)
            {
                String name = uploadNamed(client, sessionId, rulesFile, err, "rules file");
                if (name == null)
                {
                    return 2;
                }
                rulesFilenames.add(name);
            }

            String runId = client.startCheck(sessionId,
                    buildRemoteRequest(args, defineXmlFilename, rulesFilenames, datasetFilter));
            LOGGER.log(System.Logger.Level.INFO, "Remote check run started: {0}", runId);

            JsonNode last;
            String status;
            do
            {
                last = client.awaitStatus(runId, REMOTE_POLL_SECONDS);
                status = last.path("status").asText();
                if (!isRemoteTerminal(status))
                {
                    LOGGER.log(System.Logger.Level.INFO, "  remote status={0} rulesExecuted={1}",
                            status, last.path("rulesExecuted").asInt());
                }
            }
            while (!isRemoteTerminal(status));

            if ("SUCCEEDED".equals(status))
            {
                // Write one file per requested format, sharing the base name — same naming rules as
                // local mode. json-2 fetches the combined v2 report (GET /report-v2); every other
                // format fetches the v1 report bytes the server serves verbatim.
                List<String> formats = resolveOutputFormats(args.outputFormats);
                Path outputBase = resolveOutputBase(args.output);
                List<Path> writtenPaths = new ArrayList<>();
                String dictionaryBasis = null;
                String ctDeclarationMismatch = null;
                String codetablesNote = null;
                for (String format : formats)
                {
                    Path path = reportPathFor(outputBase, format);
                    String body = "json-2".equals(format) ? client.fetchReportV2(runId)
                            : client.fetchReport(runId);
                    Files.writeString(path, body, StandardCharsets.UTF_8);
                    writtenPaths.add(path);
                    if (dictionaryBasis == null)
                    {
                        dictionaryBasis = conformanceNoteOf(body, "Dictionary_Basis");
                    }
                    if (ctDeclarationMismatch == null)
                    {
                        ctDeclarationMismatch = conformanceNoteOf(body, "CT_Declaration_Mismatch");
                    }
                    if (codetablesNote == null)
                    {
                        codetablesNote = conformanceNoteOf(body, CODETABLES_KEY);
                    }
                }
                // D13 surface 5 holds in remote mode too: the degradation line the local path
                // prints must not vanish just because the engine ran on the server. The fetched
                // report carries it as Conformance_Details/Dictionary_Basis — and, since
                // PLAN-report-conformance-fields R7, the CT declaration mismatch the same way.
                if (dictionaryBasis != null)
                {
                    err.println("Dictionary basis: " + dictionaryBasis);
                }
                if (ctDeclarationMismatch != null)
                {
                    err.println("CT selection: " + ctDeclarationMismatch);
                }
                if (codetablesNote != null)
                {
                    err.println(CODETABLES_LINE_PREFIX + codetablesNote);
                }
                LOGGER.log(System.Logger.Level.INFO,
                        "Validation complete (remote): {0} findings. Report: {1}",
                        last.path("findingCount").asInt(0), writtenPaths.stream()
                                .map(Path::toString).collect(Collectors.joining(", ")));
                return 0;
            }

            JsonNode message = last.get("message");
            err.println("Error: remote run " + status
                    + (message != null && !message.isNull() ? ": " + message.asText() : ""));
            // PLAN-bugfix-archive-run-options-and-remote-exit-code RO-D10: a run the server
            // refused for its input or options exits 2, as the same failure does locally; a run
            // that broke, a cancelled run and a server without the kind (released before it) exit
            // 1. The structured kind decides - no message is matched.
            return "FAILED".equals(status) && "INPUT".equals(last.path("failureKind").asText()) ? 2
                    : 1;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            err.println("Error: remote validation interrupted.");
            return 2;
        }
        catch (IOException e)
        {
            err.println("Error: remote validation failed: " + e.getMessage());
            return 2;
        }
    }


    /** Uploads the {@code -d} data library (directory contents, or a single file). */
    private static boolean uploadData(RemoteValidationClient client, String sessionId, Args args,
            PrintStream err)
        throws IOException, InterruptedException
    {
        if (args.data == null)
        {
            return true;
        }
        Path dataPath = Path.of(args.data);
        if (!Files.exists(dataPath))
        {
            err.println("Error: data path not found: " + dataPath);
            return false;
        }
        if (Files.isDirectory(dataPath))
        {
            try (var stream = Files.list(dataPath))
            {
                for (Path file : stream.filter(Files::isRegularFile).sorted().toList())
                {
                    client.uploadFile(sessionId, file, file.getFileName().toString());
                }
            }
        }
        else
        {
            client.uploadFile(sessionId, dataPath, dataPath.getFileName().toString());
        }
        return true;
    }


    /**
     * {@link Path#of} that answers {@code null} instead of throwing {@link InvalidPathException}
     * for a string the platform cannot parse ({@code PLAN-bugfix-engine-define} JZ).
     */
    private static @Nullable Path parsePath(String aPath)
    {
        try
        {
            return Path.of(aPath);
        }
        catch (InvalidPathException e)
        {
            return null;
        }
    }


    /** Uploads a single named file; returns its bare name, or {@code null} if missing/absent. */
    private static @Nullable String uploadNamed(RemoteValidationClient client, String sessionId,
            @Nullable String path, PrintStream err, String label)
        throws IOException, InterruptedException
    {
        if (path == null)
        {
            return null;
        }
        Path p = parsePath(path);
        if (p == null || !Files.exists(p))
        {
            // PLAN-bugfix-engine-define JZ (confirmation look LOW-8): --remote skips the local
            // define pre-check, so an unparseable path (a URI string on Windows, a NUL) is caught
            // here too — the clean message, never Path.of's InvalidPathException stack trace
            err.println("Error: " + label + " not found: " + (p == null ? path : p));
            return null;
        }
        String filename = p.getFileName().toString();
        client.uploadFile(sessionId, p, filename);
        return filename;
    }

    /**
     * The remote translation of {@code -rd}: the reference files to stage into the session, and the
     * {@code datasetFilter} that must accompany them so they are <b>not</b> validated.
     *
     * @param uploads
     *            reference members to upload, in {@code -rd} order, collisions already dropped.
     * @param datasetFilter
     *            the positive filter naming exactly the members that stay validation targets. Never
     *            empty — an empty filter means "validate everything" server-side.
     */
    private record ReferenceDataPlan(List<Path> uploads, List<String> datasetFilter)
    {
    }


    /**
     * Lists one directory's entries — the {@code -d} / {@code -rd} listing seam of the remote
     * reference-data plan (F68). An {@link IOException} while listing a directory that exists is
     * reachable only by a permission fault, which root CI runners ignore, so a test hands a lister
     * that throws.
     */
    @FunctionalInterface
    interface DirectoryLister
    {

        /**
         * The entries of one directory, in no particular order.
         *
         * @param aDir
         *            the directory.
         * @return its entries.
         * @throws IOException
         *             if the directory cannot be listed.
         */
        List<Path> list(Path aDir) throws IOException;
    }

    /** The production {@link DirectoryLister}: {@link Files#list}, materialised and closed. */
    static final DirectoryLister FILES_LIST = aDir ->
    {
        try (java.util.stream.Stream<Path> entries = Files.list(aDir))
        {
            return entries.toList();
        }
    };

    /**
     * Translates {@code -rd} / {@code --reference-data} into a <b>complement</b>
     * {@code datasetFilter} for {@code --remote} mode.
     *
     * <p>
     * A REST session is one flat directory that <i>is</i> the data library, so a reference dataset
     * cannot be staged "beside" it — it lands inside it. The engine already draws the
     * target/reference line there: {@code StudyValidationService.loadDatasets} marks a member a
     * validation target iff the filter is empty or names it, and everything else becomes a
     * {@code ReferenceDataset} — visible to cross-dataset rules, never validated. That is exactly
     * {@code -rd}'s contract, so the CLI uploads the reference members and sends a filter that
     * names only the study's own members.
     * </p>
     *
     * <p>
     * <b>Precedence when both {@code -ds} and {@code -rd} are given: {@code -ds} MINUS
     * {@code -rd}.</b> The two are not independent lists and neither silently wins — a name that
     * appears in both is a <i>reference</i>, because letting it stay a target would validate a
     * reference dataset, the exact failure {@code -rd} exists to prevent. Without {@code -ds} the
     * target list is derived from the {@code -d} members the CLI is about to upload.
     * </p>
     *
     * <p>
     * A reference member whose name collides with a study member (after extension-stripping) is
     * dropped rather than uploaded — mirroring {@code loadReferenceLibrary}'s "domain already
     * loaded from primary library" skip, and avoiding a flat-namespace upload conflict.
     * </p>
     *
     * @param args
     *            the parsed arguments; {@code referenceData} is non-empty.
     * @param err
     *            stream for the error / note text.
     * @param aLister
     *            lists the {@code -d} / {@code -rd} directories ({@link #FILES_LIST} in
     *            production).
     * @return the plan, or {@code null} when the translation is impossible (message printed).
     */
    private static @Nullable ReferenceDataPlan planReferenceData(Args args, PrintStream err,
            DirectoryLister aLister)
    {
        if (args.data != null && !Files.exists(Path.of(args.data)))
        {
            // Same message and exit code uploadData would produce later: a typo'd -d must read as
            // a bad path, not as "the -rd translation needs -d".
            err.println("Error: data path not found: " + Path.of(args.data));
            return null;
        }
        List<String> studyMembers;
        try
        {
            studyMembers = listStudyMembers(args.data, aLister);
        }
        catch (IOException e)
        {
            err.println("Error: cannot list --data directory " + args.data + ": " + e.getMessage());
            return null;
        }
        if (studyMembers.isEmpty() && args.datasets.isEmpty())
        {
            err.println("Error: -rd / --reference-data in --remote mode needs -d / --data (or "
                    + "-ds / --dataset) to name the validation targets: the reference members are "
                    + "excluded from a positive datasetFilter, which cannot be derived from "
                    + "nothing.");
            return null;
        }

        Set<String> studyKeys = new LinkedHashSet<>();
        for (String member : studyMembers)
        {
            studyKeys.add(datasetKey(member));
        }

        Set<String> referenceKeys = new LinkedHashSet<>();
        List<Path> uploads = new ArrayList<>();
        for (String path : args.referenceData)
        {
            List<Path> members = referenceMembers(path, err, aLister);
            if (members == null)
            {
                return null;
            }
            for (Path member : members)
            {
                String name = fileName(member);
                String key = datasetKey(name);
                if (studyKeys.contains(key) || !referenceKeys.add(key))
                {
                    err.println("Note: reference dataset " + name + " skipped — " + key
                            + " is already provided by the study library or an earlier -rd path.");
                    continue;
                }
                uploads.add(member);
            }
        }

        // -ds names the targets when given; otherwise every -d member is one. Either way the
        // reference members are subtracted, so -rd wins over -ds on a name in both.
        List<String> targetNames = args.datasets.isEmpty() ? studyMembers
                : List.copyOf(args.datasets);
        List<String> filter = new ArrayList<>();
        for (String target : targetNames)
        {
            if (!referenceKeys.contains(datasetKey(target)))
            {
                filter.add(target);
            }
        }
        if (filter.isEmpty())
        {
            err.println("Error: -rd / --reference-data names every dataset that would have been "
                    + "validated, leaving no validation targets. An empty datasetFilter means "
                    + "\"validate everything\" server-side, which would validate the reference "
                    + "data — refusing rather than inverting -rd's contract.");
            return null;
        }
        return new ReferenceDataPlan(uploads, filter);
    }


    /**
     * Lists the data files a {@code -rd} path contributes as reference members: the regular files
     * of a directory, or the file itself. A {@code define.xml} inside a reference directory is
     * skipped — the session namespace is flat, so it would collide with the study's own define, and
     * the reference members are loaded here as plain tables rather than through a define.
     *
     * @return the members, or {@code null} when the path is unusable (message printed).
     */
    private static @Nullable List<Path> referenceMembers(String path, PrintStream err,
            DirectoryLister aLister)
    {
        Path p = Path.of(path);
        if (!Files.exists(p))
        {
            err.println("Error: reference data path not found: " + p);
            return null;
        }
        if (!Files.isDirectory(p))
        {
            if (isDefineXml(fileName(p)))
            {
                err.println("Error: -rd " + p + " names a define.xml file directly, which is not "
                        + "supported in --remote mode: uploads are staged into one flat session "
                        + "directory and the define's href closure is not resolved, so the "
                        + "referenced datasets would never arrive. Pass the directory holding "
                        + "the reference datasets instead.");
                return null;
            }
            return List.of(p);
        }
        List<Path> members = new ArrayList<>();
        try
        {
            for (Path file : aLister.list(p).stream().filter(Files::isRegularFile).sorted()
                    .toList())
            {
                if (isDefineXml(fileName(file)))
                {
                    err.println("Note: reference define.xml " + file + " is not uploaded in "
                            + "--remote mode — the flat session namespace would collide with the "
                            + "study's own define.xml. Reference members load as plain tables.");
                    continue;
                }
                members.add(file);
            }
        }
        catch (IOException e)
        {
            err.println("Error: cannot list reference data directory " + p + ": " + e.getMessage());
            return null;
        }
        return members;
    }


    /** Lists the bare file names {@link #uploadData} will stage from {@code -d}. */
    private static List<String> listStudyMembers(@Nullable String data, DirectoryLister aLister)
        throws IOException
    {
        if (data == null)
        {
            return List.of();
        }
        // planReferenceData has already rejected a -d that does not resolve.
        Path p = Path.of(data);
        if (!Files.isDirectory(p))
        {
            return List.of(fileName(p));
        }
        return aLister.list(p).stream().filter(Files::isRegularFile).sorted()
                .map(CdiscValidate::fileName).toList();
    }


    /** True for the literal {@code define.xml} name the reference-library convention uses. */
    private static boolean isDefineXml(String filename)
    {
        return "define.xml".equalsIgnoreCase(filename);
    }


    /**
     * Normalises a dataset name or file name to the comparison key the engine uses when matching
     * {@code datasetFilter} entries against library members: the part before the last {@code .},
     * upper-cased. Mirrors {@code StudyValidationService.stripExtUpper}, which is package-private
     * in the engine module, so {@code dm.xpt}, {@code dm.json} and {@code DM} all compare equal.
     */
    static String datasetKey(String name)
    {
        int dot = name.lastIndexOf('.');
        String base = dot >= 0 ? name.substring(0, dot) : name;
        return base.toUpperCase(Locale.ROOT);
    }


    /**
     * Maps parsed args onto the REST check-request body (server-side-only params are omitted).
     * {@code datasetFilter} is supplied by the caller rather than read from {@code args.datasets}:
     * in {@code --remote} mode it carries the {@code -rd} complement (see
     * {@link #planReferenceData}), which is {@code -ds} minus the reference members.
     */
    private static Map<String, Object> buildRemoteRequest(Args args,
            @Nullable String defineXmlFilename, List<String> rulesFilenames,
            List<String> datasetFilter)
    {
        Map<String, Object> req = new LinkedHashMap<>();
        if (!args.metadataProducts.isEmpty())
        {
            // Raw tokens, resolved server-side against the server's own metadata cache.
            req.put("metadataProducts", new ArrayList<>(args.metadataProducts));
        }
        putIfNotNull(req, "useCase", args.useCase);
        putIfNotNull(req, "defineXmlFilename", defineXmlFilename);
        putIfNotNull(req, "defineVersion", args.defineVersion);
        if (!args.includeRules.isEmpty())
        {
            req.put("includeRules", args.includeRules);
        }
        if (!args.excludeRules.isEmpty())
        {
            req.put("excludeRules", args.excludeRules);
        }
        if (!args.rulesPackages.isEmpty())
        {
            req.put("rulesPackages", args.rulesPackages);
        }
        if (!rulesFilenames.isEmpty())
        {
            req.put("rulesFilenames", rulesFilenames);
        }
        if (!datasetFilter.isEmpty())
        {
            req.put("datasetFilter", new ArrayList<>(datasetFilter));
        }
        req.put("ruleThreads", args.ruleThreads);
        // PLAN-report-conformance-fields review M1: -me and -sl used to be dropped here, so a
        // remote run silently used the server's defaults while the local run honoured them (and
        // the report then said so — Issue_Limit_Per_Rule is the value the SERVER applied). The
        // REST CheckRunRequest has carried both fields all along; Severity serialises to its
        // JSON display value ("Warning"), which the server's parser accepts.
        putIfNotNull(req, "maxErrorsPerRule", args.maxErrorsPerRule);
        putIfNotNull(req, "severityThreshold", args.severityThreshold);
        // PLAN-feature-remote-collected-date-convention P4: the run's declarations travel as the
        // REST request states them, each key only when declared (CDC-D2: an undeclared run puts
        // none of them, so its request stays byte-identical)
        Map<String, Object> collectedDates = new LinkedHashMap<>();
        if (!args.dateMonthNames.isEmpty())
        {
            // one table per occurrence, split as the local path splits it
            List<List<String>> tables = new ArrayList<>();
            for (String table : args.dateMonthNames)
            {
                tables.add(List.of(table.split(",", -1)));
            }
            collectedDates.put("monthNames", tables);
        }
        if (!args.dateLayouts.isEmpty())
        {
            collectedDates.put("layouts", new ArrayList<>(args.dateLayouts));
        }
        if (!args.dateUnknownTokens.isEmpty())
        {
            // only the parts the user named; an empty list declares none
            Map<String, List<String>> unknownTokens = new LinkedHashMap<>();
            declaredUnknownTokens(args.dateUnknownTokens)
                    .forEach((part, tokens) -> unknownTokens.put(part, new ArrayList<>(tokens)));
            collectedDates.put("unknownTokens", unknownTokens);
        }
        if (!collectedDates.isEmpty())
        {
            req.put("collectedDates", collectedDates);
        }
        if (!args.datasetDomains.isEmpty())
        {
            // CDC-D8: the raw NAME=DOMAIN strings, every repetition kept, so the server's engine
            // sees a dataset declared with two domains as the local run does
            req.put("datasetDomains", new ArrayList<>(args.datasetDomains));
        }
        if (!args.cdashScenarios.isEmpty())
        {
            req.put("cdashScenarios", new ArrayList<>(args.cdashScenarios));
        }
        if (!args.controlledTerminologyPackages.isEmpty())
        {
            // RS1c (C10): the -ct list as given, order kept - the server's run then uses exactly
            // these, as the local run does (its request check refuses an id its store lacks)
            req.put("ctPackages", new ArrayList<>(args.controlledTerminologyPackages));
        }
        return req;
    }


    /**
     * Why a {@code --remote} run must not send its {@code -ct} list, or {@code null} when it may
     * (RV-O13-M-A L2): the list travels as the request's {@code ctPackages}, as given, and the
     * server refuses a blank id or an id named twice with a 400 — after the session's uploads. A
     * local run is not checked here: its engine reads the list as a set.
     *
     * @param aIds
     *            the {@code -ct} ids, in order
     * @return the refusal, naming the flag and the id, or {@code null}
     */
    static @Nullable String remoteCtRefusal(List<String> aIds)
    {
        Set<String> seen = new HashSet<>();
        for (String id : aIds)
        {
            if (id.isBlank())
            {
                return "-ct / --controlled-terminology-package was given a blank package id; in "
                        + "--remote mode the list is sent to the server as given. Name each "
                        + "package, e.g. -ct sdtmct-2024-03-29.";
            }
            if (!seen.add(id))
            {
                return "-ct names '" + id + "' twice; in --remote mode the list is sent to the "
                        + "server as given, and it refuses a repeated package. Give each package "
                        + "once.";
            }
        }
        return null;
    }


    /**
     * The {@code /api/info} capability each declaring flag of the run needs (CDC-D1), flag →
     * capability in the request's order; empty for an undeclared run, which then makes no probe
     * (CDC-D2).
     *
     * @param args
     *            the parsed arguments
     * @return flag → capability for every flag the run uses
     */
    static Map<String, String> declaredCapabilities(Args args)
    {
        Map<String, String> needed = new LinkedHashMap<>();
        if (!args.dateMonthNames.isEmpty())
        {
            needed.put("--date-month-names", "collectedDates.monthNames");
        }
        if (!args.dateLayouts.isEmpty())
        {
            needed.put("--date-layout", "collectedDates.layouts");
        }
        if (!args.dateUnknownTokens.isEmpty())
        {
            needed.put("--date-unknown-token", "collectedDates.unknownTokens");
        }
        if (!args.datasetDomains.isEmpty())
        {
            needed.put("--dataset-domain", "datasetDomains");
        }
        if (!args.cdashScenarios.isEmpty())
        {
            needed.put("--cdash-scenario", "cdashScenarios");
        }
        if (!args.controlledTerminologyPackages.isEmpty())
        {
            // RS1c (C10): a server without the field would run the define's or the Trial
            // Summary's CT instead, silently - refused before any upload like every declaration
            needed.put("-ct", "ctPackages");
        }
        return needed;
    }


    /**
     * Why the server must not get this declared run (CDC-D1), or {@code null} when it lists every
     * capability the run needs. A non-200 answer, an unreadable body and an absent
     * {@code capabilities} list (a server released before the list existed, which would ignore the
     * keys) are each a refusal; a missing capability names every flag the server lacks. A 401, 403
     * or 407 is a credentials problem, not an old server (review finding L-a3): its refusal names
     * the credential options — the proxy's own for a 407 — and, as every other call does, the
     * {@code detail} of the answer's body.
     *
     * @param baseUrl
     *            the {@code --remote} URL, as the refusal names it
     * @param info
     *            the server's {@code GET /api/info} answer
     * @param needed
     *            flag → capability, from {@link #declaredCapabilities}
     * @return the refusal text (without the {@code Error: } prefix), or {@code null}
     */
    static @Nullable String capabilityRefusal(String baseUrl,
            RemoteValidationClient.ServerInfo info, Map<String, String> needed)
    {
        String remedy = "; run locally or upgrade the server.";
        if (info.status() != 200)
        {
            String credentialsRemedy = switch (info.status())
            {
            case 401, 403 -> "; check the credentials: --remote-token, or --remote-user and"
                    + " --remote-password.";
            case 407 -> "; a proxy on the way demands its own credentials: check the proxy"
                    + " settings, or run locally.";
            default -> null;
            };
            if (credentialsRemedy == null)
            {
                return "the server at " + baseUrl + " did not answer GET /api/info (HTTP "
                        + info.status() + ")" + remedy;
            }
            return "the server at " + baseUrl + " did not answer GET /api/info (HTTP "
                    + info.status() + (info.detail().isEmpty() ? "" : " - " + info.detail()) + ")"
                    + credentialsRemedy;
        }
        if (!info.readable())
        {
            return "the server at " + baseUrl + " answered GET /api/info with an unreadable body"
                    + remedy;
        }
        List<String> lacking = new ArrayList<>();
        needed.forEach((flag, capability) ->
        {
            if (!info.capabilities().contains(capability))
            {
                lacking.add(flag + " (" + capability + ")");
            }
        });
        if (lacking.isEmpty())
        {
            return null;
        }
        String named = (info.service() + " " + info.version()).strip();
        return "the server at " + baseUrl + " (" + (named.isEmpty() ? "unnamed" : named)
                + ") does not take " + String.join(", ", lacking) + remedy;
    }


    private static void putIfNotNull(Map<String, Object> map, String key, @Nullable Object value)
    {
        if (value != null)
        {
            map.put(key, value);
        }
    }


    private static boolean isRemoteTerminal(String status)
    {
        return "SUCCEEDED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
    }


    /**
     * The run-time {@code Codetables:} line of a local run (G-350 V1 / V3), from the assembled
     * report header's {@link #CODETABLES_KEY} note, or {@code null} when the report carries none
     * (no codetable rule SKIPPED for the store).
     */
    static @Nullable String codetablesLine(ReportSections aSections)
    {
        Object note = aSections.conformanceDetails().get(CODETABLES_KEY);
        return note == null ? null : CODETABLES_LINE_PREFIX + note;
    }


    /**
     * The run-level note {@code aKey} ({@code Dictionary_Basis} or {@code CT_Declaration_Mismatch})
     * carried by a fetched remote report body, or {@code null} when the run was healthy (each field
     * is present only on a degraded run) or the body is not JSON. {@code findValue} searches the
     * tree, so both the v1 layout ({@code Conformance_Details.<key>}) and any nesting the v2 report
     * uses are found without pinning this client to one shape.
     */
    private static @Nullable String conformanceNoteOf(String aReportBody, String aKey)
    {
        try
        {
            JsonNode basis = new com.fasterxml.jackson.databind.ObjectMapper().readTree(aReportBody)
                    .findValue(aKey);
            return basis != null && basis.isTextual() ? basis.asText() : null;
        }
        catch (com.fasterxml.jackson.core.JacksonException _)
        {
            return null; // Not JSON — the written report file still carries whatever was sent.
        }
    }


    /**
     * {@code --seed-cache} / {@code --seed-cache-from-dir} / {@code --seed-cache-from-api}:
     * rebuilds the unified metadata store from the Python engine's pickle metadata (or, with an API
     * key, from the live CDISC Library API), so users get a working store — plan §5.1's two
     * seeders, one store. Runs standalone and exits; no validation input is read.
     *
     * @param aArgs
     *            the parsed arguments.
     * @param aErr
     *            the error stream for usage and failure messages.
     * @return the process exit code: 0 on success, 2 on a usage error, 1 when the seeder throws,
     *         when the seed report carries warnings, when the source yielded no metadata at all — a
     *         seeding step that produced nothing is not a successful one —, when the seed would
     *         drop products the store holds and {@code --seed-force} is not given, or when another
     *         program replaced the store during the seed. A loss {@code --seed-force} publishes
     *         leaves the exit code alone: it was asked for, and its {@code dropped:} lines are not
     *         warnings.
     */
    private int seedCache(Args aArgs, PrintStream aErr)
    {
        int sources = (aArgs.seedCache != null ? 1 : 0) + (aArgs.seedCacheFromDir != null ? 1 : 0)
                + (aArgs.seedCacheFromApi ? 1 : 0) + (aArgs.seedCodetables ? 1 : 0);
        if (sources > 1)
        {
            aErr.println("Error: --seed-cache, --seed-cache-from-dir, --seed-cache-from-api and "
                    + "--seed-codetables are mutually exclusive.");
            return 2;
        }

        // Target resolution: -ca wins, else the engine's CDISC_METADATA_STORE /
        // cdisc.metadata.store, else the app default (the default tier, mapped onto
        // ~/.cumbaDataBrowser/metadata-cache.zip).
        // ⚠ Unlike a READ, the target need not exist — seeding is what creates it — so this does
        // not go through StoreMetadataProviderFactory.resolveConfiguredFile.
        Path target = resolveSeedTargetStore(aArgs);
        // G-350 (ENG-D21): the codetables folder, when one is named, rebuilds the store's
        // codetables part; without one the existing store's part is carried forward (dropped by
        // --seed-overwrite, which ignores the existing store whole).
        StoreSeedOptions options = StoreSeedOptions.of(target).withRefresh(aArgs.seedOverwrite)
                .withFetchedAt(java.time.Instant.now().toString())
                .withCodetablesDir(codetablesDir(aArgs, System::getenv));

        try
        {
            StagedSeed staged;
            if (aArgs.seedCacheFromApi)
            {
                CdiscLibraryAccess access = CdiscLibraryAccess.openIfConfigured().orElse(null);
                if (access == null)
                {
                    aErr.println("Error: --seed-cache-from-api needs a CDISC Library API key "
                            + "(CDISC_API_KEY / cdisc.library.api.key). Use --seed-cache to seed "
                            + "from the pickle archive without a key.");
                    return 2;
                }
                staged = runSeeder(new WebApiStoreSeeder(access)::seed, options, aArgs.seedDryRun,
                        aArgs.seedForce);
            }
            else
            {
                try (PickleSource source = buildPickleSource(aArgs))
                {
                    staged = runSeeder(new PickleStoreSeeder(source)::seed, options,
                            aArgs.seedDryRun, aArgs.seedForce);
                }
            }
            StoreSeedReport report = staged.report();

            boolean nothingSeeded = yieldedNothing(report);
            String verb = aArgs.seedDryRun ? "seeding (dry run)"
                    : nothingSeeded ? "not written" : "seeded";
            LOGGER.log(System.Logger.Level.INFO, "Metadata store {0} at {1}: {2}", verb, target,
                    report.summary());
            // D3, the installDictionaries template: the summary, the misses and the warnings go
            // to the operator's stream, not only to the logger, and the report decides the exit
            // code — a green "seed" step must mean a filled store.
            aErr.println("Metadata store " + verb + " at " + target + ": " + report.summary());
            for (String missed : report.ctPackagesMissed())
            {
                aErr.println("  missing: " + missed);
            }
            // SL-C6: the products a --seed-force run publishes the store without. Never warnings
            // (a loss the operator asked for leaves the exit code alone).
            for (String line : staged.droppedLines(target))
            {
                LOGGER.log(System.Logger.Level.INFO, "  {0}", line);
                aErr.println("  " + line);
            }
            for (String warning : report.warnings())
            {
                LOGGER.log(System.Logger.Level.WARNING, "  {0}", warning);
                aErr.println("  warning: " + warning);
            }
            // The per-entry detail (stale errata with their reasons): the summary only counts
            // them, so the ids reach the operator here. Not warnings — they leave the exit code.
            for (String detail : report.details())
            {
                aErr.println("  detail: " + detail);
            }
            // G-350 V1 at seed time: what the codetables part now holds (or why it is not
            // seeded). Each line starts "codetables: "; they are never warnings.
            for (String line : report.codetableLines())
            {
                aErr.println("  " + line);
            }
            if (nothingSeeded)
            {
                aErr.println("Error: the seed source yielded no metadata, so " + target
                        + " is unchanged. Check --seed-cache / --seed-ref / --seed-repo-path "
                        + "(or --seed-cache-from-dir / --seed-cache-from-api): the run that "
                        + "follows would find an empty store and skip every library-dependent "
                        + "rule.");
            }
            return nothingSeeded || !report.warnings().isEmpty() ? 1 : 0;
        }
        catch (IOException | RuntimeException e)
        {
            // The engine's refusal to overwrite a NEWER-build store is neutral (review round 2,
            // M-NEWER d); this surface names its own explicit-refresh switch.
            String remedy = seedRefusalRemedy(e);
            aErr.println("Error: metadata store seeding failed: " + e.getMessage() + remedy);
            LOGGER.log(System.Logger.Level.DEBUG, "metadata store seeding failed", e);
            return 1;
        }
    }


    /**
     * This surface's remedy for the engine's NEUTRAL seed refusals (review round 2, M-NEWER d;
     * review REV-C L-2): a store of a newer format, or a codetables part a newer reader wrote while
     * no codetables folder is given; empty for any other failure.
     */
    static String seedRefusalRemedy(Throwable aFailure)
    {
        if (aFailure.getCause() instanceof StoreFormatException sf && sf.writtenByNewerBuild())
        {
            return " Pass --seed-overwrite to replace it deliberately, or upgrade this tool.";
        }
        if (aFailure.getCause() instanceof CodetablesFromNewerReaderException)
        {
            return " Pass --codetables-dir to re-seed them from the codetables folder, or"
                    + " --seed-overwrite to drop them deliberately, or upgrade this tool.";
        }
        return "";
    }

    /** How {@code --seed-codetables} tells the operator to get a store first (CTU-C2). */
    private static final String SEED_FIRST = "Seed one first with --seed-cache, "
            + "--seed-cache-from-dir or --seed-cache-from-api.";

    /**
     * {@code --seed-codetables} (PLAN-feature-corej-cli-codetables-update, gap SRW-G3): rebuilds
     * the codetables part of an EXISTING store from the codetables folder and changes nothing else
     * — no source is read, no product or CT package is acquired (the data browser's <i>Seed from →
     * Codetables folder only</i>). The folder comes from {@code --codetables-dir} by its precedence
     * ({@link #codetablesDir}) and is required; the target is the seed's ({@code -ca} &gt; the
     * configured store &gt; the application default).
     *
     * <p>
     * The write is the seed's own staged path, {@link #runSeeder} with the update as its step on
     * the staging copy (CTU-C2): the sweep, the staging lock, the target's state read before the
     * baseline copy and compared before the move (a store another program published meanwhile is
     * not overwritten). A dry run is the store class's own, which writes nothing. Two of
     * {@code runSeeder}'s behaviours are decided before it runs, because they would mean something
     * else here: a missing store (it would create the target's directories and seed from nothing),
     * and a store holding no product and no CT package (a report that {@linkplain #yieldedNothing
     * yields nothing} is silently not published). A store that does not open goes on to the update,
     * which refuses it with the store's own message; this mode's remedy is
     * {@link #codetablesRefusalRemedy} (the seed's names {@code --seed-overwrite}, a usage error
     * here).
     * </p>
     *
     * @param aArgs
     *            the parsed arguments.
     * @param aErr
     *            the error stream for usage, report and failure messages.
     * @return the process exit code: 0 when the codetables were updated (or the dry run passed); 2
     *         on a usage error (no codetables folder, {@code --seed-overwrite}); 1 when there is no
     *         store, when it holds no metadata, or when the update is refused or fails — a folder
     *         of zero editions over held codetables, a store of another format, a store another
     *         program replaced during the update.
     */
    private int seedCodetables(Args aArgs, PrintStream aErr)
    {
        if (aArgs.seedOverwrite)
        {
            aErr.println("Error: --seed-overwrite cannot be combined with --seed-codetables: it "
                    + "ignores the existing store, and this mode updates the existing store's "
                    + "codetables only.");
            return 2;
        }
        Path folder = codetablesDir(aArgs, System::getenv);
        if (folder == null)
        {
            aErr.println("Error: --seed-codetables needs a codetables folder: --codetables-dir, "
                    + ENV_CODETABLES_DIR + " or -D" + SP_CODETABLES_DIR);
            return 2;
        }
        Path target = resolveSeedTargetStore(aArgs);
        if (!Files.isRegularFile(target))
        {
            aErr.println("Error: there is no metadata store at " + target + ". " + SEED_FIRST);
            return 1;
        }
        if (holdsNoMetadata(target))
        {
            aErr.println(
                    "Error: the metadata store at " + target + " holds no metadata. " + SEED_FIRST);
            return 1;
        }
        try
        {
            // A dry run is the store class's own (T2 L1): it reads the folder and the store,
            // applies every refusal and writes nothing - no temporary copy, and every message names
            // the real store. A real run is the seed's staged path, the staging copy updated in
            // place (the update's contract allows aTarget == aStore).
            StoreSeedReport report = aArgs.seedDryRun
                    ? codetablesUpdates.update(target, target, folder, true)
                    : runSeeder(
                            aOptions -> codetablesUpdates.update(aOptions.target(),
                                    aOptions.target(), folder, false),
                            StoreSeedOptions.of(target), false, false).report();
            String verb = aArgs.seedDryRun ? "codetables update (dry run)" : "codetables updated";
            LOGGER.log(System.Logger.Level.INFO, "Metadata store {0} at {1}: {2}", verb, target,
                    report.summary());
            aErr.println("Metadata store " + verb + " at " + target + ": " + report.summary());
            for (String line : report.codetableLines())
            {
                aErr.println("  " + line);
            }
            return 0;
        }
        catch (IOException | RuntimeException e)
        {
            // The store's format refusal is neutral and ends without a full stop; the remedy is
            // this mode's own sentence.
            String message = String.valueOf(e.getMessage());
            String remedy = codetablesRefusalRemedy(e);
            aErr.println("Error: metadata store codetables update failed: " + message
                    + (remedy.isEmpty() || message.endsWith(".") ? "" : ".") + remedy);
            LOGGER.log(System.Logger.Level.DEBUG, "metadata store codetables update failed", e);
            return 1;
        }
    }


    /**
     * Whether the store at {@code aStore} holds no product and no CT package, counted as
     * {@link StoreCodetablesUpdate} counts them; {@code false} for a store that does not open (the
     * update refuses that one with the store's own message).
     */
    private static boolean holdsNoMetadata(Path aStore)
    {
        try (MetadataStore store = MetadataStore.open(aStore))
        {
            return new StoreCatalogue(store).heldProducts().isEmpty()
                    && store.heldCtPackageIds().isEmpty();
        }
        catch (IOException | RuntimeException e)
        {
            LOGGER.log(System.Logger.Level.DEBUG, "{0} did not open to count its metadata: {1}",
                    aStore, e.getMessage());
            return false;
        }
    }


    /**
     * {@code --seed-codetables}' remedy for a store of another format (CTU-C2 3): a newer build's
     * store needs a newer tool, an older build's a full seed first; empty for any other failure.
     * The format refusal is found on the failure itself, its cause, or — where the staged run
     * renamed the staging file in its message ({@link #naming(Exception, String)}) — the original
     * it keeps as a suppressed exception.
     */
    static String codetablesRefusalRemedy(Throwable aFailure)
    {
        List<Throwable> candidates = new ArrayList<>();
        candidates.add(aFailure);
        Throwable cause = aFailure.getCause();
        if (cause != null)
        {
            candidates.add(cause);
        }
        candidates.addAll(List.of(aFailure.getSuppressed()));
        for (Throwable candidate : candidates)
        {
            if (candidate instanceof StoreFormatException sf)
            {
                return sf.writtenByNewerBuild() ? " Upgrade this tool."
                        : " Seed it again with a --seed-cache* mode first.";
            }
        }
        return "";
    }

    /** One store seeder's {@code seed}, as a shape {@link #runSeeder} can drive. */
    @FunctionalInterface
    private interface StoreSeeding
    {

        StoreSeedReport seed(StoreSeedOptions aOptions) throws IOException;
    }

    /**
     * Runs a seeder against a <b>staging</b> copy of the target and decides what reaches the real
     * target. The engine's seeders always rebuild and replace their target; this surface has three
     * reasons to keep that away from the real one:
     * <ul>
     * <li>{@code --seed-dry-run}, which the engine's seeders do not have: the run seeds a temporary
     * file pre-loaded with a copy of the existing store (so the fetched/carried split reports
     * exactly what a real run would do) and then discards it;</li>
     * <li>a seed that {@linkplain #yieldedNothing yields no metadata} (F-cli-05): its diagnosis
     * says the target "is unchanged", and it must be. Seeding the target directly wrote an empty
     * store on a fresh home and, under {@code --seed-overwrite} (which ignores the existing store
     * whole), REPLACED a filled store with an empty one;</li>
     * <li>a seed that {@linkplain #productLoss drops a product} the existing store holds: one that
     * is neither seeded nor carried (RV-CLI-SEED H1, RV-SEEDFIX M2). A store corrected under
     * another errata register cannot carry its products, so a source that offers only some of them
     * (a partial pickle folder, a CDISC Library fetch that failed) published a store without the
     * rest, and one that offers none a CT-only store, with exit 0. Without {@code --seed-force} the
     * seed is refused, naming the real target, the products it would drop and {@code --seed-force};
     * the store keeps its bytes. With it the seed is published and the returned {@link StagedSeed}
     * lists the dropped products (SL-C12: the force overrides product loss only, never "yielded
     * nothing" nor the engine's own newer-format refusal). A store written by a NEWER build, whose
     * products this build cannot list, is replaced only by a seed holding products (RV-SEEDFIX L1)
     * or under {@code --seed-force}; an OLDER one holds nothing this build can serve and is
     * re-seeded like a fresh home (RV-SEEDFOLD-confirm MED-A). A seed onto a fresh home (no store
     * yet) has nothing to lose: published, partial or not, with its warnings and exit code.</li>
     * </ul>
     * A real run also does not publish over a store another program published while it ran (SL-C14:
     * the data browser's store is this surface's default target, and its seeds take minutes): the
     * target's state is read before the baseline copy and compared before the move, and a change is
     * refused, {@code --seed-force} or not ({@link TargetState}). A real run sweeps the staging
     * files an interrupted run left (only those whose lock is free: never a live run's, RV-SEEDFIX
     * M1; {@link #sweepStaleStaging}), stages beside the target under a lock it holds for the whole
     * run (so the publishing move is atomic, as the seeder's own), moves the staging file onto the
     * target only when the seed yielded metadata and keeps the products (or {@code --seed-force}
     * accepts their loss), and removes every directory level it created for nothing. Its report
     * names the real target.
     *
     * @return the report and, under {@code --seed-force}, the products the published store no
     *         longer holds
     */
    private static StagedSeed runSeeder(StoreSeeding aSeeding, StoreSeedOptions aOptions,
            boolean aDryRun, boolean aForce)
        throws IOException
    {
        Path target = aOptions.target().toAbsolutePath();
        Path parent = target.getParent();
        if (parent == null)
        {
            throw new IOException("store target has no parent directory: " + target);
        }
        // The outermost directory this run creates (null: none, or a dry run, which creates none
        // and so removes none).
        @Nullable
        Path firstCreated = aDryRun ? null : firstMissing(parent);
        boolean published = false;
        try
        {
            if (!aDryRun)
            {
                Files.createDirectories(parent);
                sweepStaleStaging(target);
            }
            // A dry run stages outside the target's directory, unlocked: it must not even create
            // the directory. A real run stages beside the target under its lock (RV-SEEDFIX M1);
            // the staging file goes first, then the lock.
            try (@Nullable
            StagingLock lock = aDryRun ? null : StagingLock.create(target))
            {
                Path staging = lock != null ? lock.staging()
                        : Files.createTempFile("metadata-cache-dry-run", ".zip");
                try
                {
                    // SL-C14: read before seedStaging's baseline copy, so a publish during the
                    // copy is caught too.
                    @Nullable
                    TargetState before = aDryRun ? null : TargetState.read(target);
                    StagedSeed staged = seedStaging(aSeeding, aOptions, staging, aDryRun, aForce);
                    if (!aDryRun && !yieldedNothing(staged.report()))
                    {
                        if (before != null && before.changed(TargetState.read(target)))
                        {
                            throw new IOException("the store at " + aOptions.target()
                                    + " changed during the seed; nothing was published. Seed"
                                    + " again.");
                        }
                        publish(staging, target);
                        published = true;
                    }
                    return aDryRun ? staged
                            : staged.withReport(
                                    retarget(staged.report(), staging, aOptions.target()));
                }
                finally
                {
                    deleteQuietly(staging);
                }
            }
        }
        finally
        {
            if (!published && firstCreated != null)
            {
                removeCreatedLevels(parent, firstCreated);
            }
        }
    }


    /**
     * Seeds {@code aStaging}, pre-loaded with a copy of the existing store, and refuses a seed that
     * must not replace it ({@link #productLoss}) unless {@code aForce}; then the dropped products
     * are read while the staged file still exists. The report still names the staging file.
     */
    private static StagedSeed seedStaging(StoreSeeding aSeeding, StoreSeedOptions aOptions,
            Path aStaging, boolean aDryRun, boolean aForce)
        throws IOException
    {
        Path target = aOptions.target().toAbsolutePath();
        HeldProducts baseline = HeldProducts.NONE;
        if (Files.isRegularFile(target))
        {
            Files.copy(target, aStaging, StandardCopyOption.REPLACE_EXISTING);
            baseline = heldProducts(target);
        }
        else
        {
            // The seeder must see an ABSENT baseline, not an empty file it would warn about.
            Files.delete(aStaging);
        }
        // The codetables folder travels into the staged run too: it reads (and reports) the
        // folder exactly as a direct run would.
        StoreSeedReport report;
        try
        {
            report = aSeeding.seed(new StoreSeedOptions(aStaging, aOptions.refresh(),
                    aOptions.fetchedAt(), aOptions.provenanceOverride(), aOptions.codetablesDir()));
        }
        catch (IOException | RuntimeException e)
        {
            String message = e.getMessage();
            String renamed = message == null || aDryRun ? message
                    : naming(message, aStaging, aOptions.target());
            if (renamed == null || renamed.equals(message))
            {
                throw e;
            }
            throw naming(e, renamed);
        }
        // Nothing at all is the diagnosis of its own (the caller's), and nothing is published.
        if (!yieldedNothing(report))
        {
            @Nullable
            String loss = productLoss(report, baseline, aStaging, aOptions.target());
            if (loss != null)
            {
                if (!aForce)
                {
                    throw new IOException(loss);
                }
                return new StagedSeed(report, droppedProducts(report, baseline, aStaging),
                        baseline.newerFormat());
            }
        }
        return new StagedSeed(report, List.of(), OptionalInt.empty());
    }

    /**
     * A staged seed's report and what its publication drops (SL-C6): a CLI-local carrier, so the
     * engine's {@link StoreSeedReport} stays as it is and the dropped keys never join its
     * {@code warnings()}, which decide the exit code.
     *
     * @param report
     *            the seed's report
     * @param dropped
     *            the products the existing store holds and the published one does not, sorted;
     *            empty unless {@code --seed-force} published a loss (and for the newer-format loss,
     *            whose products cannot be listed)
     * @param newerFormat
     *            the format version of the NEWER-build store {@code --seed-force} replaced with a
     *            product-less seed; empty otherwise
     */
    record StagedSeed(StoreSeedReport report, List<String> dropped, OptionalInt newerFormat)
    {

        StagedSeed
        {
            dropped = List.copyOf(dropped);
        }


        StagedSeed withReport(StoreSeedReport aReport)
        {
            return new StagedSeed(aReport, dropped, newerFormat);
        }


        /** The {@code dropped:} lines {@code seedCache} prints: one per product. */
        List<String> droppedLines(Path aTarget)
        {
            if (newerFormat.isPresent())
            {
                return List.of("dropped: the products of the format " + newerFormat.getAsInt()
                        + " store at " + aTarget + ", which this build cannot list");
            }
            return dropped.stream().map(key -> "dropped: " + key).toList();
        }
    }


    /**
     * The state of a seed target that tells a publication by another program apart (SL-C4 /
     * SL-C14): presence, and for a present target its size, modification and creation times. No
     * {@code fileKey()}: vfat, exFAT, CIFS {@code noserverino} and some FUSE mounts synthesise
     * inode numbers that can change for an untouched file (CL-O21 L2). Two same-size writes inside
     * one modification-time tick escape (FAT's 2 s granularity), harmless in practice: two seeds
     * published within 2 s hold the same content. Nor does it close the window between the final
     * read and the move (microseconds), or see through a file system that caches attributes (SMB /
     * CIFS {@code actimeo}).
     *
     * @param present
     *            whether the target exists
     * @param size
     *            its size, 0 when absent
     * @param modified
     *            its last-modified time, {@code null} when absent
     * @param created
     *            its creation time, {@code null} when absent
     */
    record TargetState(boolean present, long size, @Nullable FileTime modified,
            @Nullable FileTime created)
    {

        private static final TargetState ABSENT = new TargetState(false, 0, null, null);

        /** Reads the target's state; a target that vanished while it was read is absent. */
        static TargetState read(Path aTarget) throws IOException
        {
            try
            {
                BasicFileAttributes attributes = Files.readAttributes(aTarget,
                        BasicFileAttributes.class);
                return new TargetState(true, attributes.size(), attributes.lastModifiedTime(),
                        attributes.creationTime());
            }
            catch (java.nio.file.NoSuchFileException _)
            {
                return ABSENT;
            }
        }


        /**
         * Whether {@code aNow} shows another publication: any component differs, the target is
         * missing now, or it was absent and is present now.
         */
        boolean changed(TargetState aNow)
        {
            return !equals(aNow);
        }
    }


    /**
     * The products an existing store holds, as the seed report counts them: the seed supplements
     * aside (they complete a store, they are not one).
     *
     * @param keys
     *            the held product keys, sorted; empty for a store written by a newer build
     * @param newerFormat
     *            the store's format version when a NEWER build wrote it: its products cannot be
     *            listed, so it counts as holding some (RV-SEEDFIX L1); empty for this build's
     *            format, an older one, or no store (RV-SEEDFOLD-confirm L-f: an explicit signal,
     *            never a sentinel version)
     */
    record HeldProducts(Set<String> keys, OptionalInt newerFormat)
    {

        /**
         * No store, an OLDER build's store, or one that does not open (unreadable): nothing this
         * build could serve.
         */
        static final HeldProducts NONE = new HeldProducts(Set.of(), OptionalInt.empty());

        HeldProducts
        {
            keys = Set.copyOf(new java.util.TreeSet<>(keys));
        }
    }

    /**
     * The products the existing store holds ({@link HeldProducts}). A store written by a NEWER
     * build holds products this build cannot list (RV-SEEDFIX L1); an OLDER build's store holds
     * nothing this build can serve (the engine refuses it and a seed re-acquires it in full: the
     * "re-seeded once" contract, RV-SEEDFOLD-confirm MED-A), nor does a store that does not open
     * otherwise (unreadable, not a store).
     */
    private static HeldProducts heldProducts(Path aStore)
    {
        try
        {
            return new HeldProducts(productKeys(aStore), OptionalInt.empty());
        }
        catch (StoreFormatException e)
        {
            return e.writtenByNewerBuild()
                    ? new HeldProducts(Set.of(), OptionalInt.of(e.foundVersion()))
                    : HeldProducts.NONE;
        }
        catch (IOException | RuntimeException e)
        {
            LOGGER.log(System.Logger.Level.DEBUG, "{0} did not open to count its products: {1}",
                    aStore, e.getMessage());
            return HeldProducts.NONE;
        }
    }


    /**
     * The product keys a store holds, by the store's own catalogue: the seed supplements aside. ⚠ A
     * full load of the store: the store module has no manifest-only read (RV-SEEDFIX L3).
     */
    private static Set<String> productKeys(Path aStore) throws IOException
    {
        Set<String> supplements = StoreSupplements.shippedKeys();
        try (MetadataStore store = MetadataStore.open(aStore))
        {
            return new StoreCatalogue(store).heldProducts().stream()
                    .filter(key -> !supplements.contains(key))
                    .collect(Collectors.toCollection(java.util.TreeSet::new));
        }
    }


    /**
     * Why a seed must not replace the existing store, or {@code null} when it may: it would drop a
     * product the store holds, one that is neither seeded nor carried (RV-CLI-SEED H1: every one;
     * RV-SEEDFIX M2: any one), or it holds no product while the store was written by a NEWER build,
     * whose products this build cannot list (RV-SEEDFIX L1, also under {@code --seed-overwrite}'s
     * deliberate replacement). No existing store, or an older build's: nothing to lose. The message
     * ends with this surface's remedy, {@code --seed-force} (SL-C12), which publishes the loss
     * ({@link #droppedProducts} then lists it); nothing downstream appends to it.
     *
     * @param aReport
     *            the staged seed's report
     * @param aBaseline
     *            what the existing store holds
     * @param aStaged
     *            the staged store, read for its product keys when the store held some
     * @param aTarget
     *            the real target, which the message names
     * @throws IOException
     *             the staged store did not open
     */
    static @Nullable String productLoss(StoreSeedReport aReport, HeldProducts aBaseline,
            Path aStaged, Path aTarget)
        throws IOException
    {
        int staged = aReport.productsSeeded() + aReport.productsCarried();
        if (aBaseline.newerFormat().isPresent())
        {
            return staged > 0 ? null
                    : aTarget + " is a format " + aBaseline.newerFormat().getAsInt() + " store,"
                            + " whose products this build cannot list, and the seed holds no"
                            + " product: publishing it would replace them with none, so the store"
                            + " is unchanged." + remedy(false);
        }
        if (aBaseline.keys().isEmpty())
        {
            return null;
        }
        int held = aBaseline.keys().size();
        boolean one = held == 1;
        if (staged == 0)
        {
            return aTarget + " holds " + products(held) + " and the seed holds none: publishing it"
                    + " would drop " + (one ? "that product" : "every one of them") + ", so the"
                    + " store is unchanged. The seed source offers no product, and the store's own"
                    + " cannot be carried (" + (one ? "it was" : "they were") + " corrected under"
                    + " another errata register, or --seed-overwrite ignores "
                    + (one ? "it" : "them") + ")." + remedy(one);
        }
        Set<String> dropped = new java.util.TreeSet<>(aBaseline.keys());
        dropped.removeAll(productKeys(aStaged));
        boolean oneDropped = dropped.size() == 1;
        return dropped.isEmpty() ? null
                : aTarget + " holds " + products(held) + " and the seed would drop "
                        + (one ? "it" : dropped.size() + " of them") + ", " + dropped
                        + ": the source does not offer " + (oneDropped ? "it" : "them")
                        + " and the store's own cannot be carried ("
                        + (oneDropped ? "it was" : "they were") + " corrected under another"
                        + " errata register, --seed-overwrite ignores "
                        + (oneDropped ? "it" : "them") + ", or " + (oneDropped ? "its" : "their")
                        + " fetch failed), so the store" + " is unchanged." + remedy(oneDropped);
    }


    /**
     * The refusal's remedy, {@code --seed-force} (SL-C12), in the singular when exactly one product
     * would be dropped (final review R1 L1, after O21 L7).
     */
    private static String remedy(boolean aOne)
    {
        return " Pass --seed-force to publish it anyway (the "
                + (aOne ? "product is" : "products are") + " dropped), or seed from a source that"
                + " offers " + (aOne ? "it" : "them") + " (a complete pickle folder or archive, or"
                + " the CDISC Library once every fetch succeeds).";
    }


    /** A count of products in words: "1 product", "2 products" (O21 L7 at a count of 1). */
    private static String products(int aCount)
    {
        return aCount + (aCount == 1 ? " product" : " products");
    }


    /**
     * The products {@link #productLoss} counts as dropped, as keys, for the {@code dropped:} lines
     * a {@code --seed-force} run prints (SL-C6): every held one when the seed holds none, else
     * those the staged store lacks; empty for a NEWER-build store, whose products cannot be listed.
     * Called while the staged store still exists.
     *
     * @throws IOException
     *             the staged store did not open
     */
    static List<String> droppedProducts(StoreSeedReport aReport, HeldProducts aBaseline,
            Path aStaged)
        throws IOException
    {
        if (aBaseline.newerFormat().isPresent() || aBaseline.keys().isEmpty())
        {
            return List.of();
        }
        Set<String> dropped = new java.util.TreeSet<>(aBaseline.keys());
        if (aReport.productsSeeded() + aReport.productsCarried() > 0)
        {
            dropped.removeAll(productKeys(aStaged));
        }
        return List.copyOf(dropped);
    }


    /**
     * Removes the staging files an earlier run left beside {@code aTarget} — interrupted (Ctrl-C,
     * kill), so its {@code finally} never ran. Only this surface's names for this target's store
     * match ({@code <store>.<digits>.staging}, its {@code .seeding} temporary and its lock), judged
     * as a SET per staging number ({@link #staleSet}): a live run holds its lock, and a concurrent
     * run (a second CLI, a REST start on the same store) must never lose its baseline (RV-SEEDFIX
     * M1). The lock file goes last. A file that cannot be removed is logged and left.
     */
    private static void sweepStaleStaging(Path aTarget)
    {
        Path dir = aTarget.getParent();
        if (dir == null)
        {
            return;
        }
        String name = aTarget.getFileName().toString();
        Pattern ours = Pattern.compile(Pattern.quote(name) + STAGING_TAIL);
        List<Path> siblings;
        try (var listing = Files.list(dir))
        {
            siblings = listing.toList();
        }
        catch (IOException | RuntimeException e)
        {
            LOGGER.log(System.Logger.Level.DEBUG, "stale staging files beside {0} not swept: {1}",
                    aTarget, e.getMessage());
            return;
        }
        Map<String, List<Path>> sets = new java.util.TreeMap<>();
        for (Path sibling : siblings)
        {
            Matcher match = ours.matcher(sibling.getFileName().toString());
            if (match.matches())
            {
                sets.computeIfAbsent(match.group(1), _ -> new ArrayList<>()).add(sibling);
            }
        }
        java.time.Instant now = java.time.Instant.now();
        sets.forEach((number, files) ->
        {
            Path lock = dir.resolve(name + "." + number + STAGING_SUFFIX + STAGING_LOCK_SUFFIX);
            if (staleSet(lock, files, now))
            {
                files.stream().filter(file -> !file.equals(lock))
                        .forEach(CdiscValidate::deleteQuietly);
                deleteQuietly(lock);
            }
        });
    }


    /**
     * Whether a staging set may be swept. With a lock file: when the lock is free and the LOCK file
     * is {@link #LOCKED_STALE_AFTER an hour} old, however young or old the staging file
     * (RV-SEEDFOLD-confirm L-a, L-d). Without one: when every file of the set is
     * {@link #UNLOCKED_STALE_AFTER a day} old. A file whose age cannot be read is young.
     */
    private static boolean staleSet(Path aLock, List<Path> aFiles, java.time.Instant aNow)
    {
        if (Files.exists(aLock, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        {
            return olderThan(aLock, aNow.minus(LOCKED_STALE_AFTER)) && !StagingLock.isHeld(aLock);
        }
        java.time.Instant before = aNow.minus(UNLOCKED_STALE_AFTER);
        return aFiles.stream().allMatch(file -> olderThan(file, before));
    }


    /** Whether {@code aFile} was last modified before {@code aTime}; unknown: not. */
    private static boolean olderThan(Path aFile, java.time.Instant aTime)
    {
        try
        {
            return Files.getLastModifiedTime(aFile).toInstant().isBefore(aTime);
        }
        catch (IOException | RuntimeException _)
        {
            return false;
        }
    }

    /**
     * The lock a live run holds on {@code <staging>.lock} for its whole run (RV-SEEDFIX M1), so a
     * concurrent run's sweep leaves its staging files alone. A file of its own, not the staging
     * file: the baseline copy and the seeder's atomic write REPLACE the staging file (a lock does
     * not follow the name), and on Windows a locked file can be neither read through another handle
     * (the seeder's) nor moved (the publication). Where the lock cannot be taken (a file system
     * without locks) the run goes on unlocked, with a warning: still correct, only unprotected
     * against a concurrent sweep, which then judges the set by its lock file's age
     * ({@link #LOCKED_STALE_AFTER}); a lock file that cannot be probed counts as held.
     */
    private static final class StagingLock implements AutoCloseable
    {

        /**
         * The lock files this JVM holds (RV-SEEDFOLD-confirm L-b), consulted before any probe: on
         * POSIX, closing a probe's channel on a file releases EVERY lock this JVM holds on it, so a
         * sweep in this JVM must never probe a lock of this JVM's own.
         */
        private static final Set<Path> HELD = java.util.concurrent.ConcurrentHashMap.newKeySet();

        private final Path staging;

        private final Path file;

        private final java.nio.channels.FileChannel channel;

        private StagingLock(Path aStaging, Path aFile, java.nio.channels.FileChannel aChannel)
        {
            staging = aStaging;
            file = aFile;
            channel = aChannel;
        }


        /** The staging file this lock guards. */
        Path staging()
        {
            return staging;
        }


        /**
         * Creates the staging file beside {@code aTarget} ({@code <store>.<digits>.staging}), then
         * creates and locks its {@code <staging>.lock}.
         */
        static StagingLock create(Path aTarget) throws IOException
        {
            Path staging = Files.createTempFile(aTarget.toAbsolutePath().getParent(),
                    aTarget.getFileName() + ".", STAGING_SUFFIX);
            try
            {
                return hold(staging);
            }
            catch (IOException | RuntimeException e)
            {
                deleteQuietly(staging);
                throw e;
            }
        }


        /**
         * Creates {@code <aStaging>.lock}, records it as held by this JVM and locks it, blocking:
         * the file is fresh and uniquely named, so only a passing probe can hold it, and only for
         * an instant (RV-SEEDFOLD-confirm L-e). A lock that cannot be taken is a warning, not a
         * failure.
         */
        private static StagingLock hold(Path aStaging) throws IOException
        {
            Path file = aStaging.resolveSibling(aStaging.getFileName() + STAGING_LOCK_SUFFIX);
            java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(file,
                    java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE);
            HELD.add(key(file));
            try
            {
                channel.lock();
            }
            catch (IOException | RuntimeException e)
            {
                LOGGER.log(System.Logger.Level.WARNING,
                        "{0} could not be locked, so this run is not protected against a concurrent"
                                + " run''s sweep: {1}",
                        file, e.getMessage());
            }
            return new StagingLock(aStaging, file, channel);
        }


        /** The key of {@code aLock} in {@link #HELD}. */
        private static Path key(Path aLock)
        {
            return aLock.toAbsolutePath().normalize();
        }


        /**
         * Whether a run holds {@code aLock}: this JVM's own ({@link #HELD}, never probed), or its
         * lock cannot be taken. An absent file is not held; a file that cannot be probed counts as
         * held (left, never swept).
         */
        static boolean isHeld(Path aLock)
        {
            if (HELD.contains(key(aLock)))
            {
                return true;
            }
            try (java.nio.channels.FileChannel probe = java.nio.channels.FileChannel.open(aLock,
                    java.nio.file.StandardOpenOption.WRITE);
                    java.nio.channels.FileLock taken = probe.tryLock())
            {
                return taken == null;
            }
            catch (java.nio.file.NoSuchFileException _)
            {
                return false;
            }
            catch (IOException | RuntimeException _)
            {
                // OverlappingFileLockException: this JVM holds it; anything else: cannot tell
                return true;
            }
        }


        /**
         * Releases the lock (closing the channel), then removes the file, then forgets it as held
         * (last: a sweep in this JVM never probes it while it exists).
         */
        @Override
        public void close()
        {
            try
            {
                channel.close();
            }
            catch (IOException e)
            {
                LOGGER.log(System.Logger.Level.WARNING, "{0} could not be closed: {1}", file,
                        e.getMessage());
            }
            deleteQuietly(file);
            HELD.remove(key(file));
        }
    }

    /**
     * Deletes a file of this run's own making; a failure is logged, never thrown — it must not
     * replace the run's real result or exception (RV-CLI-SEED L3).
     */
    private static void deleteQuietly(@Nullable Path aFile)
    {
        if (aFile == null)
        {
            return;
        }
        try
        {
            Files.deleteIfExists(aFile);
        }
        catch (IOException | RuntimeException e)
        {
            LOGGER.log(System.Logger.Level.WARNING, "{0} could not be removed: {1}", aFile,
                    e.getMessage());
        }
    }


    /** The outermost missing directory of {@code aDir}'s ancestry ({@code aDir} included). */
    private static @Nullable Path firstMissing(Path aDir)
    {
        @Nullable
        Path missing = null;
        for (@Nullable
        Path level = aDir; level != null && !Files.exists(level); level = level.getParent())
        {
            missing = level;
        }
        return missing;
    }


    /**
     * Removes the directory levels this run created, innermost first, up to {@code aFirstCreated};
     * a level that is no longer empty (someone else wrote there meanwhile) stops it, and a level
     * that existed before is never reached.
     */
    private static void removeCreatedLevels(Path aDir, Path aFirstCreated)
    {
        for (@Nullable
        Path level = aDir; level != null
                && level.startsWith(aFirstCreated); level = level.getParent())
        {
            try
            {
                Files.deleteIfExists(level);
            }
            catch (DirectoryNotEmptyException _)
            {
                LOGGER.log(System.Logger.Level.DEBUG, "{0} is not empty - kept", level);
                return;
            }
            catch (IOException | RuntimeException e)
            {
                LOGGER.log(System.Logger.Level.WARNING, "{0} could not be removed: {1}", level,
                        e.getMessage());
                return;
            }
        }
    }


    /**
     * Whether a seed report carries no metadata at all — no product and no CT package, seeded or
     * carried. Seed supplements and codetables do not count: they complete a store, they are not
     * one (F-cli-05).
     */
    static boolean yieldedNothing(StoreSeedReport aReport)
    {
        return aReport.productsSeeded() + aReport.productsCarried() == 0
                && aReport.ctPackagesFetched() + aReport.ctPackagesCarried() == 0;
    }


    /**
     * A refusal of the staged seed as the operator must read it: the seeder names the file it was
     * given, the staging file, which the operator never named and which is gone once the run ends.
     * The message names the real target instead; the cause stays, so the surface's remedy
     * ({@link #seedRefusalRemedy}) still recognises the refusal, and the original is kept as a
     * suppressed exception.
     */
    private static IOException naming(Exception aFailure, String aMessage)
    {
        IOException renamed = new IOException(aMessage, aFailure.getCause());
        renamed.addSuppressed(aFailure);
        return renamed;
    }


    /**
     * {@code aText} with the staging file's path replaced by the target's where it is the whole
     * path (RV-CLI-SEED L1): the seeder's own temporary file {@code <staging>NNN.seeding} keeps its
     * name, so a failed move onto the staging file never reads as one onto the real target.
     */
    private static String naming(String aText, Path aStaging, Path aTarget)
    {
        return aText.replaceAll(Pattern.quote(aStaging.toString()) + "(?![\\w.-])",
                Matcher.quoteReplacement(aTarget.toString()));
    }


    /** Replaces the target with the staged store: atomically where the file system can. */
    private static void publish(Path aStaging, Path aTarget) throws IOException
    {
        try
        {
            Files.move(aStaging, aTarget, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        }
        catch (AtomicMoveNotSupportedException _)
        {
            Files.move(aStaging, aTarget, StandardCopyOption.REPLACE_EXISTING);
        }
    }


    /**
     * The report as the seeder would have written it for the real target, not the staging file: the
     * target, and every line that can name the file (warnings, misses, details, codetables lines,
     * reference-list lines). Every list the report carries is copied: a copy through a narrower
     * constructor drops the newer ones (PLAN-feature-store-iso3166-countries: the reference-list
     * lines vanished from {@code details()}).
     */
    private static StoreSeedReport retarget(StoreSeedReport aReport, Path aStaging, Path aTarget)
    {
        UnaryOperator<List<String>> lines = list -> list.stream()
                .map(line -> naming(line, aStaging, aTarget)).toList();
        return new StoreSeedReport(aReport.productsSeeded(), aReport.productsCarried(),
                aReport.ctPackagesFetched(), aReport.ctPackagesCarried(),
                lines.apply(aReport.ctPackagesMissed()), lines.apply(aReport.warnings()),
                aReport.sourceRef(), aTarget, aReport.storeBytes(), aReport.normalisations(),
                aReport.errataApplied(), lines.apply(aReport.errataStale()),
                aReport.errataUnreached(), aReport.errataNotApplicable(),
                lines.apply(aReport.footnoteLabels()), aReport.supplemented(),
                lines.apply(aReport.supplementSkipped()), lines.apply(aReport.supplementReplaced()),
                lines.apply(aReport.codetableLines()), lines.apply(aReport.referenceListLines()));
    }


    /**
     * The codetables folder a seed run reads (G-350): {@code --codetables-dir} &gt;
     * {@code COREJ_CODETABLES_DIR} &gt; {@code corej.codetablesDir} — the
     * {@code --dictionaries-dir} precedence — else {@code null}, which carries the existing store's
     * codetables forward. A named folder that is not a directory fails the seed (the store's reader
     * names it), never a silent carry-forward.
     *
     * @param aArgs
     *            the parsed arguments ({@code --codetables-dir}).
     * @param aEnv
     *            the environment lookup, {@code System::getenv} in production (a test hands a fake,
     *            as for {@link #installTargetDir}).
     * @return the folder, or {@code null} when none is configured.
     */
    static @Nullable Path codetablesDir(Args aArgs, UnaryOperator<String> aEnv)
    {
        if (aArgs.codetablesDir != null && !aArgs.codetablesDir.isBlank())
        {
            return Path.of(aArgs.codetablesDir).toAbsolutePath();
        }
        String env = aEnv.apply(ENV_CODETABLES_DIR);
        if (env != null && !env.isBlank())
        {
            return Path.of(env).toAbsolutePath();
        }
        String sysProp = System.getProperty(SP_CODETABLES_DIR);
        if (sysProp != null && !sysProp.isBlank())
        {
            return Path.of(sysProp).toAbsolutePath();
        }
        return null;
    }


    /** Chooses the download or local-directory pickle source from the seeding options. */
    private PickleSource buildPickleSource(Args aArgs) throws IOException
    {
        if (aArgs.seedCacheFromDir != null)
        {
            return new LocalPickleSource(Path.of(aArgs.seedCacheFromDir));
        }
        // arity="0..1" with fallbackValue="" means a bare --seed-cache yields "": use the default.
        String repo = aArgs.seedCache == null || aArgs.seedCache.isBlank()
                ? HttpArchivePickleSource.DEFAULT_REPO_URI
                : aArgs.seedCache;
        String repoPath = aArgs.seedRepoPath == null || aArgs.seedRepoPath.isBlank()
                ? HttpArchivePickleSource.DEFAULT_REPO_PATH
                : aArgs.seedRepoPath;
        return archives.forRepo(repo, aArgs.seedRef, repoPath, aArgs.seedArchiveUrlTemplate,
                aArgs.seedWorkDir == null ? null : Path.of(aArgs.seedWorkDir));
    }


    /**
     * The store file a seed run writes: {@code -ca} wins, else the engine's configured store
     * (environment variable before system property), else the application default (the store's
     * default tier) — which, being a target to CREATE, is used whether or not it exists yet. With
     * none of the three there is nothing to seed: a usage error naming them.
     */
    private static Path resolveSeedTargetStore(Args aArgs)
    {
        if (aArgs.cache != null && !aArgs.cache.isBlank())
        {
            return Path.of(aArgs.cache).toAbsolutePath();
        }
        Path configured = MetadataCacheLocator.configuredStore();
        if (configured != null)
        {
            return configured.toAbsolutePath();
        }
        return MetadataCacheLocator.configuredDefaultStore().map(Path::toAbsolutePath)
                .orElseThrow(() -> new UsageException("No metadata store to seed: pass -ca, or set "
                        + MetadataCacheLocator.ENV_METADATA_STORE + ", "
                        + MetadataCacheLocator.SP_METADATA_STORE + " or "
                        + MetadataCacheLocator.SP_METADATA_STORE_DEFAULT + "."));
    }

    /**
     * The types whose code columns need house format 2 for labels (decodes of MedDRA / WHODrug).
     */
    private static final List<String> LABELLED_CODE_TYPES = List.of("meddra", "whodrug");

    /** The type whose house format 3 adds the LLT hierarchy levels (UG-D3). */
    private static final String MEDDRA = "meddra";

    /**
     * PLAN-dictionary-backed-formats B4: one line per installed MedDRA / WHODrug version still in
     * house format 1 — the installer writes format 2 or later, whose {@code decodes} carry the
     * labels of their code columns (for a reader that shows them); validation verdicts are the same
     * either way. PLAN-engine-corpus-unowned-gaps UG-D3: one line too per MedDRA version in house
     * format 2 — format 3 adds the LLT levels, without which the LLT checks SKIP; the line says to
     * re-install without {@code --skip-installed}, which leaves an installed version as it is.
     *
     * @param aStore
     *            the store the install mode wrote to.
     * @return the warning lines, empty when nothing predates format 2 or the store is absent.
     */
    static List<String> houseFormat1Warnings(Path aStore)
    {
        List<String> out = new ArrayList<>();
        for (String type : LABELLED_CODE_TYPES)
        {
            Path typeDir = aStore.resolve(type);
            if (!Files.isDirectory(typeDir))
            {
                continue;
            }
            List<Path> versionDirs;
            try (java.util.stream.Stream<Path> versions = Files.list(typeDir))
            {
                versionDirs = versions.filter(Files::isDirectory).sorted().toList();
            }
            catch (IOException | UncheckedIOException ex)
            {
                // B-T review lane 2 L3: a listing error is reported, never a failed install
                out.add("could not list " + typeDir + " (" + ex.getMessage()
                        + ") — its house formats are unknown");
                continue;
            }
            for (Path versionDir : versionDirs)
            {
                for (String name : List.of(type + ".json", type + ".json.gz"))
                {
                    Path file = versionDir.resolve(name);
                    if (!Files.isRegularFile(file))
                    {
                        continue;
                    }
                    try
                    {
                        int houseFormat = HouseDictionaryReader.readHeader(file).houseFormat();
                        if (houseFormat < ValueMapDictionary.HOUSE_FORMAT_2)
                        {
                            out.add(type + " " + versionDir.getFileName() + " is house format 1 — "
                                    + "re-install it (--" + type + " <dir>) to add the code "
                                    + "labels of house format 2");
                        }
                        else if (MEDDRA.equals(type)
                                && houseFormat < ValueMapDictionary.HOUSE_FORMAT_3)
                        {
                            // UG-D3: no LLT level, so no LLT checks; --skip-installed would leave
                            // the file as it is, so the remedy says so
                            out.add(type + " " + versionDir.getFileName() + " is house format "
                                    + houseFormat + ": no LLT checks — re-install it (--" + type
                                    + " <dir>, without --skip-installed)");
                        }
                    }
                    catch (IOException | RuntimeException ex)
                    {
                        // B-T review lane 2 L3: per file — one unreadable file no longer ends the
                        // scan of its type's other versions, and it is named, not logged at DEBUG
                        out.add("could not read " + file + " (" + ex.getMessage()
                                + ") — its house format is unknown");
                    }
                }
            }
        }
        return out;
    }


    /**
     * {@code --install-dictionaries}: installs dictionaries into the versioned store, records each
     * selection in {@code selected-versions.json}, writes each type's licence notice beside its
     * data and its provenance into {@code SOURCES.md}, and exits — a standalone maintenance mode
     * structured like {@link #seedCache} (D3). No validation input is read, and the target
     * directory is <b>created</b> rather than required to exist (D4 exempts install mode from the
     * resolver's hard-error-on-missing rule).
     *
     * <p>
     * Acquisition (Phase 7a, D12: on the operator's machine, nothing redistributed): the three
     * credential-free dictionaries — MED-RT, UNII, neoplasm — are <b>downloaded</b> when their
     * option is given bare, and a run naming no input at all installs exactly those three. A local
     * directory always wins over a download. LOINC needs a free account and SNOMED, MedDRA and
     * WHODrug a licensed distribution, so those four read local paths only; requested bare, they
     * are reported as skipped with the reason, not treated as an error.
     * </p>
     *
     * @param aArgs
     *            the parsed arguments.
     * @param aErr
     *            the stream for the summary, warnings, and usage / failure messages.
     * @return the process exit code: 0 on success, 2 on a usage error, 1 when any type failed —
     *         failures are per type (D11 best-effort): the rest are still attempted and the
     *         summary, skipped and warning lines still print, so a partial install is never
     *         reported as "nothing installed".
     */
    private int installDictionaries(Args aArgs, PrintStream aErr)
    {
        Map<String, String> inputs = aArgs.installerInputs();
        if (inputs.isEmpty())
        {
            // Phase 7a: with no input named, install everything acquirable without credentials —
            // the single-command, zero-configuration route the plan requires for these three.
            inputs = new LinkedHashMap<>();
            for (String type : DOWNLOADABLE_TYPES)
            {
                inputs.put(type, "");
            }
        }
        Path target = installTargetDir(aArgs, System::getenv);
        boolean failed = false;
        try
        {
            if (!aArgs.dictDryRun)
            {
                Files.createDirectories(target);
            }
            DictionaryInstaller installer = installers.create(target, aArgs.dictDryRun,
                    aArgs.dictSkipInstalled);
            for (Map.Entry<String, String> e : inputs.entrySet())
            {
                String type = e.getKey();
                // D11's best-effort contract, matching the container entrypoints' auto-convert
                // loop: one type's failure (a typo'd path, one blocked download host) is recorded
                // and the REMAINING types are still attempted — and the summary below still
                // prints, so the operator is told what DID land. The exit code stays 1.
                try
                {
                    // Ownership passes to DictionaryInstaller.install, which closes the source in
                    // its own try-with-resources; every type reaching it has a converter.
                    @SuppressWarnings("PMD.CloseResource")
                    DictionarySource source;
                    if (!e.getValue().isBlank())
                    {
                        source = new LocalDictionarySource(Path.of(e.getValue()));
                    }
                    else if (DOWNLOADABLE_TYPES.contains(type))
                    {
                        source = downloads.forType(type);
                    }
                    else
                    {
                        installer.getReport().skipped(type + ": no local distribution path given — "
                                + ("loinc".equals(type)
                                        ? "downloading LOINC needs a free loinc.org account "
                                                + "and is not automated; download the release "
                                                + "and pass --loinc <dir>"
                                        : "this dictionary is supplied under your own licence; "
                                                + "pass --" + type + " <dir>"));
                        continue;
                    }
                    installer.install(source, converterFor(type),
                            DictionaryLicences.noticeFor(type),
                            DictionaryLicences.extraFilesFor(type), aArgs.setDefaultDictionaries);
                }
                catch (IOException | RuntimeException ex)
                {
                    failed = true;
                    installer.getReport()
                            .warning(type + ": dictionary install failed: " + ex.getMessage()
                                    + " — the remaining dictionaries were still " + "attempted");
                    LOGGER.log(System.Logger.Level.DEBUG, "dictionary install failed for " + type,
                            ex);
                }
            }
            InstallReport report = installer.getReport();
            // D3: verify the write landed before claiming success — a report entry is a claim,
            // the file on disk is the fact. A failed verification no longer aborts the summary:
            // the operator still needs to know what else was installed.
            if (!aArgs.dictDryRun)
            {
                for (Map.Entry<String, String> ins : report.getInstalled().entrySet())
                {
                    Path versionDir = target.resolve(ins.getKey()).resolve(ins.getValue());
                    if (!Files.isRegularFile(versionDir.resolve(ins.getKey() + ".json"))
                            && !Files.isRegularFile(versionDir.resolve(ins.getKey() + ".json.gz")))
                    {
                        failed = true;
                        aErr.println("Error: " + ins.getKey() + " " + ins.getValue()
                                + " was reported installed but no dictionary file exists at "
                                + versionDir);
                    }
                }
            }
            aErr.println((aArgs.dictDryRun ? "Dictionary install (dry run) into "
                    : "Dictionaries installed into ") + target + ": " + report.summary());
            for (String skip : report.getSkipped())
            {
                aErr.println("  skipped: " + skip);
            }
            for (String warning : report.getWarnings())
            {
                aErr.println("  warning: " + warning);
            }
            // Surface where each dictionary's terms landed (D12: the operator, not coreJ, is the
            // party bound by them), and where the provenance record is.
            if (!aArgs.dictDryRun && !report.getInstalled().isEmpty())
            {
                for (Map.Entry<String, String> ins : report.getInstalled().entrySet())
                {
                    aErr.println("  terms: "
                            + target.resolve(ins.getKey()).resolve(ins.getValue())
                                    .resolve("LICENSES")
                            + " — review the licence or terms-of-use notice written there");
                }
                aErr.println("  provenance: " + target.resolve(DictionaryInstaller.SOURCES_FILE));
            }
            for (String stale : houseFormat1Warnings(target))
            {
                aErr.println("  warning: " + stale);
            }
            return failed ? 1 : 0;
        }
        catch (IOException | RuntimeException e)
        {
            // Only failures OUTSIDE the per-type loop land here (e.g. the store root itself
            // cannot be created) — there is nothing partial to summarise.
            aErr.println("Error: dictionary install failed: " + e.getMessage());
            LOGGER.log(System.Logger.Level.DEBUG, "dictionary install failed", e);
            return 1;
        }
    }


    /**
     * The install target: D4 precedence (explicit flag &gt; {@code COREJ_DICTIONARIES_DIR} &gt;
     * {@code corej.dictionariesDir} &gt; {@code ./dictionaries}) — resolved as a plain path, never
     * through {@code DictionaryDirectoryResolver}, whose hard-error-on-missing contract must not
     * apply to a mode that creates its target.
     *
     * @param aArgs
     *            the parsed arguments ({@code --dictionaries-dir}).
     * @param aEnv
     *            the environment lookup, {@code System::getenv} in production (F67: a JVM cannot
     *            set its own environment, so a test hands a fake here, as
     *            {@code MetadataCacheLocator.configuredStore(UnaryOperator)} does).
     * @return the store root to install into.
     */
    private static Path installTargetDir(Args aArgs, UnaryOperator<String> aEnv)
    {
        if (aArgs.dictionariesDir != null && !aArgs.dictionariesDir.isBlank())
        {
            return Path.of(aArgs.dictionariesDir);
        }
        String env = aEnv.apply(DictionaryDirectoryResolver.ENV_DIR);
        if (env != null && !env.isBlank())
        {
            return Path.of(env);
        }
        String sysProp = System.getProperty(DictionaryDirectoryResolver.SP_DIR);
        if (sysProp != null && !sysProp.isBlank())
        {
            return Path.of(sysProp);
        }
        return Path.of(DictionaryDirectoryResolver.DEFAULT_DIR);
    }


    /** One converter per installable dictionary type (D1: raw layouts are installer inputs). */
    private static DictionaryConverter converterFor(String aType)
    {
        return switch (aType)
        {
        case "meddra" -> new MedDraConverter();
        case "whodrug" -> new WhoDrugConverter();
        case "loinc" -> new LoincConverter();
        case "medrt" -> new MedRtConverter();
        case "unii" -> new UniiConverter();
        case "snomed" -> new SnomedConverter();
        case "neoplasm" -> new NeoplasmConverter();
        case "hgnc" -> new HgncConverter();
        default -> throw new IllegalArgumentException("no converter for dictionary type " + aType);
        };
    }


    /**
     * The download source for one of the {@link #DOWNLOADABLE_TYPES}. The base URLs are overridable
     * through system properties — {@value #SP_EVS_BASE_URL} for the two NCI EVS artefact sets,
     * {@value #SP_UNII_ARCHIVE_URL} for precisionFDA and {@value #SP_HGNC_URL} for the
     * genenames.org HGNC complete set — so tests (and a mirror deployment) can point the installer
     * at another host; the defaults are the public authorities.
     */
    static DictionaryDownloads httpDownloads()
    {
        return CdiscValidate::downloadSourceFor;
    }


    private static DictionarySource downloadSourceFor(String aType)
    {
        String evsBase = System.getProperty(SP_EVS_BASE_URL,
                HttpDictionarySource.DEFAULT_EVS_BASE_URL);
        return switch (aType)
        {
        case "medrt" -> HttpDictionarySource.medRt(evsBase);
        case "neoplasm" -> HttpDictionarySource.neoplasm(evsBase);
        case "unii" -> HttpDictionarySource.unii(System.getProperty(SP_UNII_ARCHIVE_URL,
                HttpDictionarySource.DEFAULT_UNII_ARCHIVE_URL));
        case "hgnc" -> HttpDictionarySource
                .hgnc(System.getProperty(SP_HGNC_URL, HttpDictionarySource.DEFAULT_HGNC_URL));
        default -> throw new IllegalArgumentException("no download source for dictionary type "
                + aType + " — it needs an account or a licensed distribution");
        };
    }


    private int run(Args args, PrintStream err) throws Exception
    {
        // Fix #119: --define-first is a process-wide preference (the RuleRunner gate reads the
        // property directly, having no per-run parameter channel) — set it before any engine work.
        if (args.defineFirst)
        {
            System.setProperty("corej.defineFirst", "true");
        }
        // --dictionaries-dir travels as a per-run StudyValidationParams field (see toParams), NOT
        // as the corej.dictionariesDir system property: the resolver ranks the sysprop BELOW
        // COREJ_DICTIONARIES_DIR, which every Docker image sets, so a sysprop pass-through would
        // silently lose the flag to the container default (and defeat the resolver's hard error
        // on a typo'd path). Install mode reads the option directly (its target may not exist
        // yet); the sysprop stays the documented lowest configured tier for operators who set it
        // themselves.
        boolean seedCacheMode = args.seedCache != null || args.seedCacheFromDir != null
                || args.seedCacheFromApi;
        if (args.installDictionaries && (seedCacheMode || args.seedCodetables))
        {
            err.println("Error: --install-dictionaries and --seed-cache / --seed-codetables are "
                    + "mutually exclusive.");
            return 2;
        }
        // Cache seeding is a standalone maintenance mode: it rebuilds the unified metadata store
        // from the Python engine's pickles (or the live CDISC Library API) and exits, without
        // touching any validation input. seedCache refuses --seed-codetables beside it (a fourth
        // mode, mutually exclusive with the three).
        if (seedCacheMode)
        {
            return seedCache(args, err);
        }
        // The codetables-only update (CTU-C1): the fourth seed mode, standalone like the others.
        if (args.seedCodetables)
        {
            return seedCodetables(args, err);
        }
        // Dictionary installation is the second standalone maintenance mode (D3: same template
        // as --seed-cache): convert local vendor distributions into the store, then exit.
        if (args.installDictionaries)
        {
            return installDictionaries(args, err);
        }
        // The data library / define.xml existence pre-checks stay in the CLI: they own the
        // user-visible "Error: ..." stderr text and the exit-code-2 contract that callers and
        // tests rely on. The service performs equivalent guards for non-CLI callers. That one of
        // -d / -dxp is given at all is Args.parse's check (a usage error), and the maintenance
        // modes above have returned already, so it is not repeated here (F63 / Wf-3).
        if (args.defineXmlPath != null)
        {
            // PLAN-bugfix-engine-define JZ (T5): a path the platform cannot parse (Path.of throws
            // InvalidPathException — a jar:file:/… URI string on Windows, a NUL) gets the same
            // clean
            // usage error as a missing file, never a stack trace; the service does the same.
            Path dxp = parsePath(args.defineXmlPath);
            if (dxp == null || !Files.exists(dxp))
            {
                // Usage error — file path supplied by user doesn't resolve. Stderr +
                // non-zero exit so it's visible regardless of log config.
                err.println(
                        "Error: define.xml not found: " + (dxp == null ? args.defineXmlPath : dxp));
                return 2;
            }
        }
        // The same pre-check for -d / --data, which the comment above claims ("the existence
        // pre-checks") but did not have. Without it a typo'd data directory reached the engine and
        // surfaced as an uncaught IOException stack trace rather than the exit-2 contract — and,
        // worse, with -vx the Define-XML report had ALREADY been written by then against the
        // typo's PARENT directory (see resolveDefineSubmissionFolder), so the Requires: folder
        // rules were evaluated against a folder the user never named. A URI library has no local
        // path to check; "" is left to resolveLibrary, which names it precisely.
        if (args.data != null && !args.data.isEmpty() && !isUriLibrary(args.data)
                && !Files.exists(Path.of(args.data)))
        {
            err.println("Error: data library not found: " + Path.of(args.data).toAbsolutePath());
            return 2;
        }

        IDataTableManager manager = validationManager();

        List<String> outputFormats = resolveOutputFormats(args.outputFormats);
        Path outputBase = resolveOutputBase(args.output);

        // Phase 7: -vx / --validate-xml runs the standalone Define-XML conformance validator on the
        // -dxp file and writes <base>.define.json. It runs first so the conformance report is
        // produced even if the data validation later short-circuits (e.g. no rules selected):
        // that independence covers FINDINGS, not an abort. A CT package named for the define run
        // (by the define's declaration or by -ct) that the store does not hold, or an old-format
        // store, ends the WHOLE invocation here with exit 2 - no define report, no dataset run,
        // no dataset report (PLAN-define-ct-evaluation T1-13 a; owner: "a run that fails is void
        // and does not need to produce any result"). parse() has already guaranteed a -dxp path
        // when the flag is set, and the file's existence was checked at the top of this method.
        if (args.validateXml)
        {
            int defineRc = runDefineConformance(args, outputBase, err);
            if (defineRc != 0)
            {
                return defineRc;
            }
        }

        // The runtime-report file name is derived from the shared output stem itself, so it is
        // independent of the chosen formats and their extensions: a json-2-only run writes
        // <base>.runtime.csv, not a name taken from its <base>.v2.json report (F62 / Wf-2).
        Path runtimePath = resolveRuntimeReportPath(args, outputBase);
        LOGGER.log(System.Logger.Level.INFO, "Writing per-rule runtime report to: {0}",
                runtimePath);

        StudyValidationResult result;
        try (BufferedWriter runtimeWriter = Files.newBufferedWriter(runtimePath,
                StandardCharsets.UTF_8))
        {
            runtimeWriter.write(
                    "domain,fileName,rowCount,columnCount,coreId,elapsedMs,status,violationCount\n");

            LibraryValidator.RuntimeListener listener = entry ->
            {
                try
                {
                    synchronized (runtimeWriter)
                    {
                        runtimeWriter.write(formatRuntimeRow(entry));
                    }
                }
                catch (IOException e)
                {
                    throw new UncheckedIOException(e);
                }
            };

            StudyValidationParams params = toParams(args, manager, listener);
            try
            {
                // The service stamps the engine jar's OWN version (PLAN-report-conformance-fields
                // D4/D5); this CLI no longer names the engine's artifact id, which is how it
                // stamped "unknown" for weeks after the 2026-09 rename.
                result = new StudyValidationService().validate(params);
            }
            catch (StudyValidationException e)
            {
                // Operational failure (no datasets, no rules, …). Stderr + exit so CLI users
                // always see it regardless of log config.
                err.println("Error: " + withStoreRemedy(e));
                return 2;
            }
        }

        // Phase 6b, D13 surface 5: a degraded dictionary run must say so where a CLI user
        // actually looks. One stderr line, printed only when the report carries a
        // Dictionary_Basis — i.e. absent whenever every dictionary rule in the run was
        // answerable, including the common case of a run with no dictionary rules at all.
        String dictionaryBasis = result.conformance().dictionaryBasis();
        if (dictionaryBasis != null)
        {
            err.println("Dictionary basis: " + dictionaryBasis);
        }
        // PLAN-report-conformance-fields R7 (define-ct §4.2 P7): the CT declaration mismatch is
        // the same kind of run-level note, printed the same way, only when the report carries it.
        // Its prefix is "CT selection:" because the note also carries the Trial Summary adoption
        // (PLAN-ct-packages-default-and-ts-source review M1, CQ7 (a)), which is no mismatch.
        String ctDeclarationMismatch = result.conformance().ctDeclarationMismatch();
        if (ctDeclarationMismatch != null)
        {
            err.println("CT selection: " + ctDeclarationMismatch);
        }
        // G-350 V1 / V3 (PLAN-corej-engine-sdtm-increment-gaps): the same kind of run-level note,
        // read from the assembled report header the writers serialise (one source of truth).
        String codetablesLine = codetablesLine(result.sections());
        if (codetablesLine != null)
        {
            err.println(codetablesLine);
        }

        // Phase E: write report(s) — one file per requested format, all sharing the base name.
        // Every format goes through the report SPI: the engine assembles neutral sections once and
        // the manager routes them to whichever writer module is on the classpath (Fix #224). There
        // is no per-format branch here any more, which is what makes a new format a pure packaging
        // change.
        ReportSections sections = result.sections();
        List<Path> writtenPaths = new ArrayList<>();
        for (String format : outputFormats)
        {
            Path path = reportPathFor(outputBase, format);
            // Never null (F64 / Wf-4): REPORT_MANAGER is a holder singleton whose registry is built
            // once, Args.parse rejected every -of value it does not know, and the default json
            // writer is a dependency of this module.
            ReportFormat reportFormat = java.util.Objects.requireNonNull(
                    REPORT_MANAGER.findReportFormat(format),
                    "Args.parse validated the format against the same registry");
            REPORT_MANAGER.writeReport(sections, path, reportFormat,
                    writerProperties(reportFormat, args));
            writtenPaths.add(path);
        }

        // Phase E2: per-dataset wall-clock runtime, written alongside the per-rule runtime CSV
        // (report-only, never printed to stdout).
        Path datasetRuntimePath = datasetRuntimePathFor(runtimePath);
        LOGGER.log(System.Logger.Level.INFO, "Writing per-dataset runtime report to: {0}",
                datasetRuntimePath);
        writeDatasetRuntimeReport(datasetRuntimePath, result);

        LOGGER.log(System.Logger.Level.INFO,
                "Validation complete: {0} findings across {1} dataset(s) in {2}s. Report: {3}",
                result.findingCount(), result.datasets().size(),
                String.format(Locale.ROOT, "%.2f", result.totalRuntimeSeconds()),
                writtenPaths.stream().map(Path::toString).collect(Collectors.joining(", ")));
        return 0;
    }


    /**
     * Maps parsed CLI arguments onto the engine-relevant service parameters.
     *
     * <p>
     * ⭐ {@code -ca} lands on {@link StudyValidationParams#metadataStore()} — the explicit tier of
     * {@code StoreMetadataProviderFactory.resolveConfiguredFile}, which outranks
     * {@code CDISC_METADATA_STORE}. That is what makes the documented "an explicit {@code -ca}
     * wins" true; {@link #applyMetadataStoreConfiguration} alone could not deliver it.
     * </p>
     */
    static StudyValidationParams toParams(Args args, IDataTableManager manager,
            LibraryValidator.RuntimeListener listener)
    {
        StudyValidationParams.Builder builder = StudyValidationParams.builder().manager(manager)
                .dataLibrary(args.data).defineXmlPath(args.defineXmlPath)
                .referenceData(args.referenceData).useCase(args.useCase)
                .metadataProducts(resolveMetadataProducts(args))
                .controlledTerminologyPackages(args.controlledTerminologyPackages)
                .defineVersion(args.defineVersion).includeRules(args.includeRules)
                .excludeRules(args.excludeRules).rulesDir(args.rulesDir)
                .rulesPackages(args.rulesPackages).rulesFiles(args.rulesFiles)
                .datasetFilter(args.datasets).datasetDomainAliasDeclarations(args.datasetDomains)
                .datasetCdashScenarioDeclarations(args.cdashScenarios)
                .collectedDateTokens(collectedDateConvention(args)).ruleThreads(args.ruleThreads)
                .dictionariesDir(args.dictionariesDir).dictionaryVersions(args.dictionaryVersions())
                // F2: -ca is the user's EXPLICIT store and travels on the params channel, the
                // factory's top tier — above CDISC_METADATA_STORE. Publishing it only into
                // cdisc.metadata.store (applyMetadataStoreConfiguration, which still runs: the
                // property is what ProductKeyResolver and --seed-cache read) put it BELOW the
                // environment variable, so an ambient store silently won. Absolutised for the
                // same reason the property is: the engine resolves it from its own CWD.
                .metadataStore(args.cache == null || args.cache.isBlank() ? null
                        : Path.of(args.cache).toAbsolutePath().toString())
                .runtimeListener(listener);
        if (args.maxErrorsPerRule != null)
        {
            builder.maxErrorsPerRule(args.maxErrorsPerRule);
        }
        if (args.severityThreshold != null)
        {
            builder.severityThreshold(args.severityThreshold);
        }
        return builder.build();
    }


    /**
     * Resolves the {@code -mp} / {@code --metadata-products} tokens onto {@code standards/...}
     * cache keys via {@link ProductKeyResolver} (unique-suffix match against the configured product
     * catalogue — since cache P4 the unified metadata store's catalogue, resolved through
     * {@code cdisc.metadata.store}, which {@code applyMetadataStoreConfiguration} has already
     * pointed at {@code -ca} or the app default; with no store only full-key tokens resolve). A
     * failed resolution is a usage error — every bad token is named at once. An omitted {@code -mp}
     * resolves to nothing here; the selected rule packages' <b>declared standards</b> then supply
     * the products (R7), which is why the flag is never mandatory. ⚠ Since R5 removed
     * {@code -s}/{@code -v} there is no implied default any more: a package that declares nothing
     * AND no {@code -mp} is refused by {@code StudyValidationService.runStandardOf}.
     */
    static List<String> resolveMetadataProducts(Args args)
    {
        if (args.metadataProducts.stream().anyMatch(ProductKeyResolver::isShortForm))
        {
            // Review round 1 (engine L4): a SHORT -mp key against an old-format store used to
            // fail as "cannot be resolved: no product catalogue" — the store's format is the
            // cause, and this surface's remedy is --seed-cache. Review round 2 (M-MP): read
            // against the store the RUN resolves (-ca first, then the ambient configuration),
            // and only when a token actually needs the catalogue - a full-form key resolves
            // verbatim and must not be vetoed by a store the run will not read.
            StoreFormatException oldFormat = ConfiguredProductCatalogue.configuredFrom(args.cache)
                    .storeFormatProblem();
            if (oldFormat != null)
            {
                throw new UsageException(oldFormat.describe() + "." + storeRemedy(oldFormat),
                        oldFormat);
            }
        }
        try
        {
            return ConfiguredProductCatalogue.resolveAllConfigured(args.metadataProducts,
                    args.cache);
        }
        catch (IllegalArgumentException e)
        {
            throw new UsageException(
                    e.getMessage() + " (acceptable product families: SDTM/SEND, ADaM, TIG)", e);
        }
    }

    // ------------------------------------------------------------------
    // Reporting helpers
    // ------------------------------------------------------------------


    private static String defaultOutputName()
    {
        String ts = LocalDateTime.now(ZoneId.systemDefault()).withNano(0)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss"));
        return "CORE-Report-" + ts + ".json";
    }

    /**
     * Known report extensions stripped when deriving the shared output base (Python parity). The
     * compound {@code .v2.json} (the combined-finding report) is listed before {@code .json} so the
     * longer suffix is stripped first.
     */
    private static final List<String> KNOWN_REPORT_EXTENSIONS = List.of(".v2.json", ".json",
            ".xlsx", ".xls");

    /**
     * Normalises the requested {@code --output-format} values: lower-cased, de-duplicated, original
     * order preserved; defaults to {@code [json]} when none were supplied.
     */
    private static List<String> resolveOutputFormats(Set<String> requested)
    {
        if (requested.isEmpty())
        {
            return List.of("json");
        }
        Set<String> out = new LinkedHashSet<>();
        for (String f : requested)
        {
            out.add(canonicalFormat(f));
        }
        return List.copyOf(out);
    }


    /**
     * Resolves the shared output base — the absolute output path with any known report extension
     * ({@code .json} / {@code .xlsx} / {@code .xls}) stripped — so every requested format is
     * written from the same stem with only the extension swapped. Falls back to the timestamped
     * default name when {@code --output} is not given.
     *
     * <p>
     * A request that names no file is refused here too, not only at parse time: a blank one
     * resolves to the working directory, whose name would become the report stem and put the
     * reports into its parent - a path nobody named.
     * </p>
     */
    static Path resolveOutputBase(@Nullable String output)
    {
        String requested = output != null ? output : defaultOutputName();
        if (!namesAFile(requested))
        {
            throw new UsageException(outputRefusal(requested));
        }
        Path raw = Path.of(requested).toAbsolutePath();
        String name = fileName(raw);
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : KNOWN_REPORT_EXTENSIONS)
        {
            if (lower.endsWith(ext))
            {
                name = name.substring(0, name.length() - ext.length());
                break;
            }
        }
        return raw.resolveSibling(name);
    }


    /**
     * Builds the report path for one format by appending the suffix the registered
     * {@link ReportFormat} declares. {@code json-2} declares {@code .v2.json}, a double extension,
     * so a combined {@code -of json,json-2} run produces {@code <base>.json} +
     * {@code <base>.v2.json} without collision — the suffix is data on the format, not a special
     * case here. An unregistered format falls back to {@code .<name>} so the error path still
     * produces a sane path.
     */
    private static Path reportPathFor(Path base, String format)
    {
        ReportFormat rf = REPORT_MANAGER.findReportFormat(canonicalFormat(format));
        String suffix = rf != null ? rf.fileSuffix() : "." + format;
        return base.resolveSibling(fileName(base) + suffix);
    }


    /**
     * Maps a user-supplied {@code --output-format} token to a registered format name.
     *
     * <p>
     * Lower-cases, and translates the one legacy alias: the CLI shipped {@code json2} before the
     * SPI made {@code json-2} the canonical name (Fix #224). The alias stays accepted forever so no
     * existing invocation or script breaks; only the canonical name is advertised.
     * </p>
     */
    private static String canonicalFormat(String format)
    {
        String lower = format.toLowerCase(Locale.ROOT);
        return "json2".equals(lower) ? "json-2" : lower;
    }


    /** The names of every registered report format, sorted, for help text and error messages. */
    private static List<String> supportedFormatNames()
    {
        return REPORT_MANAGER.getSupportedReportFormats().stream().map(ReportFormat::name).sorted()
                .toList();
    }


    /**
     * Translates the CLI's own options into the writer's <em>declared</em> properties.
     *
     * <p>
     * Only {@code -mr / --max-report-rows} has a counterpart today, and it is matched by the
     * property <b>name</b> the writer declares rather than by importing the writer's class — which
     * is the whole point: the CLI does not depend on the XLSX report module. A format that does not
     * declare {@code maxRowsPerSheet} simply gets an empty map.
     * </p>
     */
    private static Map<Property, String> writerProperties(ReportFormat format, Args args)
    {
        if (args.maxReportRows == null)
        {
            return Map.of();
        }
        Map<Property, String> properties = new LinkedHashMap<>();
        for (Property property : ServiceReportManager.getInstance().getWriterProperties(format))
        {
            if (MAX_ROWS_PER_SHEET.equals(property.name()))
            {
                properties.put(property, String.valueOf(args.maxReportRows));
            }
        }
        return properties;
    }


    /**
     * Whether {@code -o} names a file the reports can be written beside: it has a file name that is
     * not {@code .} or {@code ..}, and something is left of it once a known report extension is
     * stripped ({@link #resolveOutputBase}). A blank value names nothing: {@code Path.of("")} is
     * the working directory, and its name is not a report name. A blank file name, or a blank stem
     * before a report extension ({@code out/  .json}), names no report either.
     */
    static boolean namesAFile(String aOutput)
    {
        if (aOutput.isBlank())
        {
            return false;
        }
        String name = fileName(Path.of(aOutput).toAbsolutePath());
        if (name.isBlank() || ".".equals(name) || "..".equals(name))
        {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : KNOWN_REPORT_EXTENSIONS)
        {
            if (lower.endsWith(ext))
            {
                return !name.substring(0, name.length() - ext.length()).isBlank();
            }
        }
        return true;
    }


    /** The usage error for an {@code -o} that names no file; a blank value is named as such. */
    private static String outputRefusal(String aOutput)
    {
        return "--output must name a file, not " + (aOutput.isBlank() ? "a blank value" : aOutput);
    }


    /**
     * The path's file name as a string, or empty for a root path ({@code getFileName() == null}).
     */
    private static String fileName(Path path)
    {
        Path name = path.getFileName();
        return name != null ? name.toString() : "";
    }

    // ------------------------------------------------------------------
    // Define-XML conformance (-vx / --validate-xml, Phase 7)
    // ------------------------------------------------------------------


    /**
     * Runs the standalone Define-XML conformance validator on the {@code -dxp} file and writes its
     * JSON report to {@code <output-base>.define.json}.
     *
     * <p>
     * <b>Controlled Terminology and the IG library are bound from the unified metadata store</b>
     * (PLAN-define-ct-evaluation): {@link DefineStoreBinding} resolves, from the store {@code -ca}
     * / {@code CDISC_METADATA_STORE} / {@code cdisc.metadata.store} names (else the seeded
     * default), the CT the run applies — an explicit {@code -ct} list outright, else the define's
     * own {@code def:Standards} declaration (owner ruling D1), merged Define-XML CT first, newest
     * first per root — and the store-backed library provider. A {@code Requires: ct} rule the bound
     * CT cannot serve (an explicit c-code it lacks, a name-keyed rule) stays SKIPPED, never
     * executes vacuously; with no store, or nothing named, the CT rules SKIP and the library rules
     * SKIP, both said on stderr ("CT basis:" / "Library basis:"). No API key is involved anywhere
     * on this path any more: the API-backed provider that once served the library rules only when
     * {@code CDISC_API_KEY} was set is gone (T1-8 a), so the define run and the dataset run read
     * the same store and cannot contradict each other.
     * </p>
     *
     * <p>
     * <b>Abort (T1-2 a, T1-13 a).</b> A CT package named for this run — declared by the define or
     * given with {@code -ct} — that the store does not hold, or a store of another format version,
     * aborts: the message goes to stderr, NO {@code report.define.json} is written, and the caller
     * returns 2 immediately without starting the dataset run. The escape hatch is {@code -ct}.
     * </p>
     *
     * <p>
     * The submission folder for {@code Requires: folder} rules is the {@code -d} data directory
     * when one is given (a single {@code -d} file contributes its parent directory), otherwise the
     * define.xml's own parent directory.
     * </p>
     *
     * @return 0 when the report was written, 2 on an abort, 1 when the engine failed while it ran
     *         (message already on {@code err} in both cases)
     */
    private int runDefineConformance(Args args, Path outputBase, PrintStream err) throws IOException
    {
        Path defineXml = Path
                .of(java.util.Objects.requireNonNull(args.defineXmlPath, "defineXmlPath"))
                .toAbsolutePath();
        DefineConformanceInput.Builder builder = DefineConformanceInput.builder(defineXml)
                .useDefaultSubmissionFolder(true);
        Path submissionFolder = resolveDefineSubmissionFolder(args);
        if (submissionFolder != null)
        {
            builder.submissionFolder(submissionFolder);
        }
        String versionOverride = normalizeDefineVersion(args.defineVersion);
        if (versionOverride != null)
        {
            builder.versionOverride(versionOverride);
        }

        // Selection intent, not a corpus: the engine resolves the packages itself, because the
        // (family, version) key is only complete once it has read the document's version.
        List<String> defineFamilies = parseDefineFamilies(args.defineFamilies);
        precheckDefineFamilies(defineFamilies, args.defineRulesDir);
        builder.rulesDir(args.defineRulesDir == null ? null : Path.of(args.defineRulesDir))
                .families(defineFamilies)
                .rulesFiles(args.defineRulesFiles.stream().map(Path::of).toList());

        // Pre-flight the one input the caller supplies directly. This used to be covered by a
        // blanket catch(UncheckedIOException) around validate(), which also swallowed engine-side
        // I/O faults — XsdValidator's "cannot read vendored schema" from a corrupt bundle jar
        // reached the operator as "invalid Define-XML rules configuration", sending them to
        // inspect their own setup for a packaging fault. Checking here keeps the usage error and
        // lets genuine engine faults surface as themselves.
        // isRegularFile AND isReadable: isReadable alone is true for a DIRECTORY, so `-dxp
        // study/define` (the folder, not the file) cleared this check, reached readAllBytes and
        // threw an uncaught UncheckedIOException — a raw stack trace where the blanket catch this
        // replaced had given a clean usage error. The upstream -dxp guard is Files.exists only,
        // so it does not cover it either.
        if (!Files.isRegularFile(defineXml) || !Files.isReadable(defineXml))
        {
            throw new UsageException("cannot read the define.xml given by -dxp: " + defineXml
                    + (Files.isDirectory(defineXml) ? " (that is a directory)" : ""));
        }

        // The store the dataset run reads too (-ca outranks the ambient configuration).
        Path storeFile = StoreMetadataProviderFactory.resolveConfiguredFile(args.cache);
        DefineStoreBinding binding;
        try
        {
            binding = DefineStoreBinding.resolve(defineXml, args.controlledTerminologyPackages,
                    storeFile);
        }
        catch (StudyValidationException e)
        {
            err.println("Error: " + withStoreRemedy(e));
            return 2;
        }
        try (binding)
        {
            builder.ctProvider(binding.ctProvider().orElse(null));
            builder.libraryProvider(binding.libraryProvider().orElse(null));

            DefineConformanceInput input = builder.build();
            DefineConformanceReport report;
            try
            {
                report = new DefineConformanceEngine().validate(input);
            }
            catch (DefineRuleSelectionException e)
            {
                // Selection and corpus problems are the caller's to fix, so they surface as usage
                // errors (exit 2). This catch must stay FIRST: the exception extends
                // IllegalStateException, which the next catch takes. The distinction is carried by
                // the exception TYPE — it was briefly carried by substring-matching the message,
                // which would have silently reclassified errors the first time one was reworded.
                String message = e.getMessage();
                throw new UsageException(
                        message != null ? message : "invalid Define-XML rule selection", e);
            }
            catch (IllegalStateException | UncheckedIOException e)
            {
                // An engine fault is NOT a usage error: reporting "invalid rules configuration"
                // for a CustomCheck that cannot be instantiated, a parser that cannot be hardened
                // or a vendored schema that cannot be read sends the operator to inspect their
                // own setup for an engine or packaging bug. It is a failed check: one line on
                // stderr, the trace at DEBUG, no report, no dataset run, exit 1 (the code the
                // escaping exception produced before, so scripts see no change).
                err.println(defineCheckFailure(e));
                LOGGER.log(System.Logger.Level.DEBUG, "Define-XML check failed", e);
                return 1;
            }

            Path target = outputBase.resolveSibling(fileName(outputBase) + ".define.json");
            JsonReportWriter.write(report, target);

            // The store counterpart of D13 surface 5 (the "Dictionary basis:" line): what CT and
            // which library this report was judged against — and, when nothing or less was bound,
            // that the CT / library rules skipped or answered empty, so a report that looks like
            // one where those rules genuinely passed is not mistaken for one. The report record
            // itself carries no basis field (it is the engine's, in cumba-corej), so the CLI says
            // it where a CLI user looks.
            printStoreBasis(binding, err);

            String byCategory = report.findingsByCategory().entrySet().stream()
                    .map(e -> e.getKey().name() + "="
                            + e.getValue().values().stream().mapToLong(Long::longValue).sum())
                    .collect(Collectors.joining(", "));
            LOGGER.log(System.Logger.Level.INFO,
                    "Define-XML conformance ({0}) complete: {1} findings [{2}]. Report: {3}",
                    report.defineVersion(), report.totalFindings(),
                    byCategory.isEmpty() ? "none" : byCategory, target);
        }
        return 0;
    }


    /**
     * The one stderr line for an engine fault of a Define-XML check: the fault's message (its class
     * name when it has none, never {@code "null"}), then its cause's message unless the fault's
     * message already carries it ({@code new IllegalStateException(cause)} takes the cause's
     * {@code toString()} as its message).
     *
     * @param aFault
     *            what the engine threw
     * @return the line, {@code Error: Define-XML check failed: ...}
     */
    static String defineCheckFailure(RuntimeException aFault)
    {
        String message = aFault.getMessage() != null ? aFault.getMessage()
                : aFault.getClass().getSimpleName();
        Throwable cause = aFault.getCause();
        String causeMessage = cause == null ? null : cause.getMessage();
        boolean causeSaid = causeMessage == null || message.contains(causeMessage);
        return "Error: Define-XML check failed: " + message
                + (causeSaid ? "" : ": " + causeMessage);
    }


    /**
     * The two basis lines of a Define-XML run, on <b>stderr</b>: the CT bound (or why none) and the
     * library store (with any product it did not hold). Printed on every {@code -vx} run — a run
     * with no store must say so where a CLI user looks, because every skip is otherwise visible
     * only inside {@code report.define.json}.
     *
     * <p>
     * Package-private and separate from {@link #runDefineConformance} so the wording is assertable
     * without an end-to-end run; the call site is pinned by the {@code -vx} tests.
     * </p>
     *
     * @param aBinding
     *            the run's binding, after the engine ran (the library half records its misses
     *            during the run)
     * @param aErr
     *            the operator's stream
     */
    static void printStoreBasis(DefineStoreBinding aBinding, PrintStream aErr)
    {
        aErr.println(aBinding.basis());
        aErr.println(aBinding.libraryBasis());
    }


    /** This surface's remedy sentence for an old- or newer-format store (leading space). */
    static String storeRemedy(StoreFormatException aProblem)
    {
        if (aProblem.writtenByNewerBuild())
        {
            return " Upgrade this tool, or replace the store with --seed-cache --seed-overwrite.";
        }
        return " Re-seed it with --seed-cache, or point -ca / CDISC_METADATA_STORE at a store of"
                + " this format.";
    }


    /**
     * The message of an operational abort, plus this surface's remedy when the cause is an
     * old-format metadata store (PLAN-define-ct-evaluation T1-10 m1: the core's message is neutral,
     * the surface that knows its remedy appends it).
     */
    static String withStoreRemedy(StudyValidationException aFailure)
    {
        String message = aFailure.getMessage();
        if (aFailure.getCause() instanceof StoreFormatException e)
        {
            return message + storeRemedy(e);
        }
        if (message != null && message.contains(net.cumba.corej.core.run.CtPresence.CT_FIELD_HATCH))
        {
            // The engine's DEFINE- and TS-source aborts name the data browser's field; on this
            // surface the same hatch is -ct (review round 1, M1; the Trial Summary source,
            // PLAN-ct-packages-default-and-ts-source CTD-2). Seeding is named only when it can
            // help: never for a package no CDISC CT release carries (5e last LOW) nor for a
            // malformed id (5e follow-up).
            String hatch = " On the command line: -ct <id> (repeatable) replaces the define's"
                    + " declaration and the Trial Summary's";
            return message.contains(net.cumba.corej.core.run.CtPresence.UNKNOWN_RELEASE)
                    || message.contains(net.cumba.corej.core.run.CtPresence.MALFORMED_ID)
                            ? message + hatch + "."
                            : message + hatch + ", and --seed-cache seeds the store.";
        }
        return message != null ? message : aFailure.getClass().getSimpleName();
    }


    /**
     * The submission folder for the Define-XML {@code Requires: folder} rules: the {@code -d} data
     * directory when given (a single {@code -d} file → its parent), or {@code null} to let the
     * {@link DefineConformanceInput} default resolve the define.xml's own parent. A {@code -d} URI
     * has no local folder, so it also falls through to {@code null}.
     */
    private static @Nullable Path resolveDefineSubmissionFolder(Args args)
    {
        if (args.data == null || isUriLibrary(args.data))
        {
            return null;
        }
        Path dataPath = Path.of(args.data).toAbsolutePath();
        if (Files.isDirectory(dataPath))
        {
            return dataPath;
        }
        if (!Files.isRegularFile(dataPath))
        {
            // Neither a directory nor a file. Returning getParent() here invented a SIBLING
            // directory: `-d study/dta` (a typo for study/data) handed study/ to the
            // Requires: folder rules, which then reported on a folder the user never named.
            // Fall through to the documented default — the define.xml's own parent.
            return null;
        }
        return dataPath.getParent();
    }


    /**
     * Whether a {@code -d / --data} value is a URI ({@code scheme://…}) rather than a local path.
     * One spelling shared by remote mode, the {@code -d} existence pre-check and the Define-XML
     * submission-folder resolution — it used to be written out three times.
     */
    private static boolean isUriLibrary(String aData)
    {
        return aData.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*");
    }


    /**
     * Parses {@code --define-family} values into trimmed, case-insensitively distinct family names
     * (the first spelling of a repeat is kept). The names are data, resolved against the define
     * corpus's {@code packages.json} — by {@link #precheckDefineFamilies} here when the manifest
     * reads, and by the engine in any case (PLAN-define-families-from-packages) — so this parser
     * carries no family list of its own.
     */
    private static List<String> parseDefineFamilies(List<String> aRaw)
    {
        List<String> families = new ArrayList<>();
        for (String raw : aRaw)
        {
            String token = raw.trim();
            if (!token.isEmpty() && families.stream().noneMatch(f -> f.equalsIgnoreCase(token)))
            {
                families.add(token);
            }
        }
        return families;
    }


    /**
     * The manifest pre-check (A-2): an unknown {@code --define-family} is a usage error naming the
     * families the corpus publishes — before the store binding and before the engine's three
     * earlier exits (a Define-XML 1.0 document, a not-well-formed one, an undetectable version),
     * each of which returns a report without ever selecting rules. Without this, {@code -vx
     * --define-family PMAD} on a 1.0 document would exit 0 where the closed enum made it exit 2.
     *
     * <p>
     * Falls through to the engine, unchanged, whenever the manifest cannot be consulted: no
     * directory resolves, the configured one does not exist, or the manifest does not read (an
     * {@code IOException} or one of the manifest's own refusals). The engine's refusal stays the
     * backstop for those cases and is mapped to exit 2 like any
     * {@code DefineRuleSelectionException}. Dropping the unknown name instead would silently narrow
     * the run.
     * </p>
     */
    private static void precheckDefineFamilies(List<String> aFamilies, @Nullable String aRulesDir)
    {
        DefineRulePackageManifest manifest;
        try
        {
            Optional<Path> dir = RuleRepository.resolveRulesDir(aRulesDir,
                    System.getenv(RuleRepository.ENV_RULES_DIR),
                    System.getProperty(RuleRepository.SP_RULES_DIR));
            if (dir.isEmpty())
            {
                return;
            }
            manifest = DefineRulePackageManifest.load(dir.get());
        }
        catch (IOException | IllegalStateException _)
        {
            return;
        }
        for (String family : aFamilies)
        {
            if (manifest.canonicalFamily(family).isEmpty())
            {
                throw new UsageException("unknown --define-family \"" + family
                        + "\"; the Define-XML corpus's packages.json publishes: "
                        + String.join(", ", manifest.families()));
            }
        }
    }


    /**
     * Normalises the {@code -dv / --define-version} value. The engine expects {@code "2.0"} /
     * {@code "2.1"}; the flag also accepts the dashed form ({@code "2-1"}). Absent stays absent
     * (the document's own version is used); anything else is a usage error.
     *
     * <p>
     * ⚑ A bogus value used to degrade silently to auto-detect. That was survivable while the
     * version only gated already-loaded rules — it now selects the rule <em>package</em>, so a typo
     * would validate the document against a version nobody chose.
     * </p>
     */
    private static @Nullable String normalizeDefineVersion(@Nullable String raw)
    {
        if (raw == null || raw.isBlank())
        {
            return null;
        }
        String v = raw.trim().replace('-', '.');
        if (!"2.0".equals(v) && !"2.1".equals(v))
        {
            // Until 2026-09-01 a bogus value silently degraded to auto-detect. That was tolerable
            // while the version only gated rules; it now SELECTS the rule package, so a typo would
            // quietly validate against a version the user did not ask for.
            throw new UsageException("-dv / --define-version must be 2.0 or 2.1 (got \"" + raw
                    + "\"). It selects the Define-XML rule package, so it is not guessed.");
        }
        return v;
    }


    /**
     * The per-rule runtime CSV: the {@code -rt} override, else {@code <base>.runtime.csv} beside
     * the reports, where {@code <base>} is the shared output stem of {@link #resolveOutputBase} —
     * never a report's file name, whose extension depends on the format ({@code json-2} writes
     * {@code .v2.json}).
     */
    private static Path resolveRuntimeReportPath(Args args, Path outputBase)
    {
        if (args.runtimeReport != null)
        {
            return Path.of(args.runtimeReport).toAbsolutePath();
        }
        return outputBase.resolveSibling(fileName(outputBase) + ".runtime.csv").toAbsolutePath();
    }


    /**
     * Sibling of the per-rule runtime CSV holding per-dataset wall-clock runtime: the per-rule
     * file's name with a trailing {@code .csv} replaced by {@code -datasets.csv} (or
     * {@code -datasets.csv} appended when it carries no {@code .csv} suffix).
     */
    private static Path datasetRuntimePathFor(Path runtimePath)
    {
        Path fileName = runtimePath.getFileName();
        String name = fileName != null ? fileName.toString() : "";
        String stem = name.toLowerCase(Locale.ROOT).endsWith(".csv")
                ? name.substring(0, name.length() - ".csv".length())
                : name;
        return runtimePath.resolveSibling(stem + "-datasets.csv");
    }


    /**
     * Writes one CSV row per dataset: domain, fileName, wall-clock runtimeMs, rulesExecuted,
     * findings.
     */
    private static void writeDatasetRuntimeReport(Path path, StudyValidationResult result)
        throws IOException
    {
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8))
        {
            writer.write("domain,fileName,runtimeMs,rulesExecuted,findings\n");
            for (DatasetExecutionSummary s : result.executionSummaries())
            {
                StringBuilder sb = new StringBuilder(64);
                appendCsv(sb, s.domain());
                sb.append(',');
                appendCsv(sb, s.fileName());
                sb.append(',').append(s.runtimeMillis());
                sb.append(',').append(s.rulesExecuted());
                sb.append(',').append(s.findings());
                sb.append('\n');
                writer.write(sb.toString());
            }
        }
    }


    private static String formatRuntimeRow(LibraryValidator.RuntimeEntry e)
    {
        StringBuilder sb = new StringBuilder(128);
        appendCsv(sb, e.domain());
        sb.append(',');
        appendCsv(sb, e.fileName());
        sb.append(',').append(e.rowCount());
        sb.append(',').append(e.columnCount());
        sb.append(',');
        appendCsv(sb, e.coreId());
        sb.append(',').append(e.elapsedMillis());
        sb.append(',');
        appendCsv(sb, e.status() != null ? e.status().name() : null);
        sb.append(',').append(e.violationCount());
        sb.append('\n');
        return sb.toString();
    }


    private static void appendCsv(StringBuilder sb, @Nullable String value)
    {
        if (value == null)
        {
            return;
        }
        boolean needsQuote = value.indexOf(',') >= 0 || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0;
        if (!needsQuote)
        {
            sb.append(value);
            return;
        }
        sb.append('"');
        for (int i = 0; i < value.length(); i++)
        {
            char c = value.charAt(i);
            if (c == '"')
            {
                sb.append('"').append('"');
            }
            else
            {
                sb.append(c);
            }
        }
        sb.append('"');
    }

    // ------------------------------------------------------------------
    // Argument parsing
    // ------------------------------------------------------------------


    private static void printUsage(PrintStream out)
    {
        out.println("Usage: CdiscValidate [options]");
        out.println();
        out.println("Required:");
        out.println("  -rp, --rules-package <name>      rule package short name, e.g.");
        out.println("                                   cdisc-sdtmig-3-4 (comma-separated and/or");
        out.println("                                   repeatable)");
        out.println();
        out.println("Data inputs (one of):");
        out.println("  -d,  --data <path|URI>           data library: directory, single file");
        out.println(
                "                                   (.sas7bdat, .xpt, .xlsx, .json, .dsjc, .parquet,");
        out.println("                                   …), or URI (file://, ssh://, …)");
        out.println("  -dxp,--define-xml-path <file>    define.xml. With -d: metadata enrichment.");
        out.println("                                   Without -d: acts as the data library too.");
        out.println();
        out.println("Output:");
        out.println(
                "  -o,  --output <file>             output file (default CORE-Report-<ts>.json)");
        out.println("  -of, --output-format " + String.join("|", supportedFormatNames()));
        out.println(
                "                                   output format(s); repeatable/comma-separated (default json)");
        out.println(
                "                                   json-2 = combined-finding report (<base>.v2.json)");
        out.println(
                "  -mr, --max-report-rows <n>       per-sheet row cap for xlsx (default 10000; 0 = unlimited)");
        out.println("  -vx, --validate-xml [y|n]        also run Define-XML conformance on -dxp,");
        out.println(
                "                                   writing <output-base>.define.json (local mode).");
        out.println(
                "                                   CT and the IG library come from the metadata");
        out.println(
                "                                   store (-ca); -ct governs this run too. A named");
        out.println(
                "                                   CT package the store lacks ABORTS the whole");
        out.println(
                "                                   invocation: exit 2, no report of either kind");
        out.println(
                "       --define-rules-dir <dir>    Define-XML rules directory for -vx (default:");
        out.println(
                "                                   $COREJ_DEFINE_RULES_DIR / -Dcorej.define.rules.dir");
        out.println("                                   / ./rules-define)");
        out.println(
                "       --define-family <family>    REQUIRED for -vx: one or more families from the");
        out.println(
                "                                   define corpus's packages.json (shipped: CDISC,");
        out.println(
                "                                   PMDA); repeatable or comma-separated; no default");
        out.println("       --define-rules-file <file>  extra Define-XML rule PACKAGE for -vx");
        out.println("                                   (repeatable; generated JSON, not YAML)");
        out.println();
        out.println("Optional:");
        out.println("  -mp, --metadata-products <p>[,<p>..]");
        out.println("                                   ordered CDISC Library products consulted");
        out.println("                                   for metadata, highest precedence first");
        out.println(
                "                                   (e.g. adam/adamig-1-3,adam/adam-occds-1-1;");
        out.println("                                   a bare product id is accepted when");
        out.println("                                   unambiguous). Metadata only - rules are");
        out.println("                                   selected by -rp. Default: the standards");
        out.println("                                   the selected packages declare.");
        out.println("  -uc, --use-case <uc>             the run's use case, one code (e.g. INDH,");
        out.println(
                "                                   PROD, NONCLIN): rules whose Scope.Use_Case");
        out.println("                                   names only other use cases are reported");
        out.println("                                   SKIPPED");
        out.println("  --define-first                   prefer declared define.xml class/subclass "
                + "over heuristics (the default)");
        out.println("  -ct, --controlled-terminology-package <pkg>");
        out.println("                                   CT package id, repeatable; governs the");
        out.println("                                   dataset run and -vx (an explicit list");
        out.println("                                   replaces the define's declared CT or,");
        out.println("                                   for the dataset run, failing that, the");
        out.println("                                   Trial Summary's)");
        out.println("  -dv, --define-version <ver>      Define-XML version");
        out.println(
                "  -r,  --rules <CORE-id>           include only matching rule ids (repeatable)");
        out.println("  -er, --exclude-rules <CORE-id>   exclude matching rule ids (repeatable)");
        out.println(
                "  -sl, --severity-level <level>    weakest check level evaluated: Reject, Error,");
        out.println(
                "                                   Warning (default) or Info. Levels below it are");
        out.println(
                "                                   not evaluated; a rule with no level at or above");
        out.println("                                   it is SKIPPED, with that reason stated.");
        out.println(
                "  -me, --max-errors-per-rule <n>   findings materialised per rule, per dataset");
        out.println(
                "                                   (default 1000, from -Dcorej.maxErrorsPerRule");
        out.println(
                "                                   then MAX_ERRORS_PER_RULE; 0 = unlimited, a");
        out.println("                                   negative value is a usage error).");
        out.println("                                   Extra violations are counted, not listed.");
        out.println(
                "                                   That default is local; without -me, --remote");
        out.println("                                   uses the server's configured default.");
        out.println(
                "  -ds, --dataset <name>[,<name>..] validate only these library members (others");
        out.println(
                "                                   become lazy references; repeatable, comma-sep)");
        out.println("       --dataset-domain <NAME>=<DOMAIN>  the CDISC domain of a dataset whose");
        out.println(
                "                                   name is not its domain code and that has no");
        out.println(
                "                                   DOMAIN column (e.g. AE_EXPORT=AE); repeatable.");
        out.println(
                "                                   A DOMAIN column and a Define-XML declaration");
        out.println("                                   win over it.");
        out.println(
                "                                   Forwarded with --remote (the server must list");
        out.println("                                   it in /api/info capabilities).");
        out.println("       --cdash-scenario <NAME>=<DOMAIN>:<SCENARIO>  the CDASHIG scenario a");
        out.println(
                "                                   dataset was collected in (split at the first");
        out.println(
                "                                   ':'; the store's exact name); repeatable. An");
        out.println(
                "                                   unknown scenario or another domain aborts.");
        out.println(
                "                                   Forwarded with --remote (the server must list");
        out.println("                                   it in /api/info capabilities).");
        out.println("       --date-unknown-token <PART>=<TOKEN>[,..]  the run's tokens for an");
        out.println(
                "                                   unknown day, month or year of a collected date");
        out.println(
                "                                   read with format= (PART day, month or year);");
        out.println("                                   repeatable; replaces that part's defaults");
        out.println(
                "                                   (day UN,UNK; month UN,UNK; year UNK,UNKN).");
        out.println(
                "                                   Forwarded with --remote (the server must list");
        out.println("                                   it in /api/info capabilities).");
        out.println("       --date-month-names <NAME>,..  the study's 12 local-language month");
        out.println(
                "                                   names, January first, read beside JAN..DEC");
        out.println(
                "                                   (format= and date_from_parts); repeatable,");
        out.println("                                   one table each.");
        out.println(
                "                                   Forwarded with --remote (the server must list");
        out.println("                                   it in /api/info capabilities).");
        out.println("       --date-layout <LAYOUT>  a collected-date layout the study declares");
        out.println(
                "                                   (DD, MM or MON, YYYY between two of - / .,");
        out.println(
                "                                   e.g. DD.MM.YYYY), read beside DD-MON-YYYY;");
        out.println(
                "                                   repeatable; a value two layouts read as two");
        out.println("                                   dates is unreadable.");
        out.println(
                "                                   Forwarded with --remote (the server must list");
        out.println("                                   it in /api/info capabilities).");
        out.println(
                "  -rd, --reference-data <path>     extra reference library (dir with define.xml");
        out.println(
                "                                   or define.xml directly); repeatable. Use to");
        out.println("                                   provide SDTM data when validating ADaM.");
        out.println(
                "  -t,  --threads <n>               rule worker threads per dataset (default 1;");
        out.println("                                   max = available CPU cores; <1 errors out)");
        out.println("  -ca, --cache <file>              unified metadata store zip (default:");
        out.println(
                "                                   CDISC_METADATA_STORE / cdisc.metadata.store");
        out.println("                                   / ~/.cumbaDataBrowser/metadata-cache.zip)");
        out.println();
        out.println("Metadata store seeding (runs standalone and exits):");
        out.println("       --seed-cache [<repoUri>]    rebuild the unified metadata store from");
        out.println("                                   the Python engine's pickle cache. Default");
        out.println(
                "                                   repo: github.com/cdisc-org/cdisc-rules-engine");
        out.println("       --seed-cache-from-dir <dir> seed from an existing pickle directory");
        out.println("       --seed-cache-from-api       seed from the live CDISC Library API");
        out.println("                                   (needs an API key)");
        out.println("       --seed-codetables           update only the existing store's");
        out.println("                                   codetables from --codetables-dir; nothing");
        out.println("                                   else changes, no source is read");
        out.println("       --seed-ref <ref>            branch/tag/commit (default: HEAD branch)");
        out.println(
                "       --seed-repo-path <path>     path in the repo (default resources/cache)");
        out.println("       --seed-archive-url-template <t>");
        out.println("                                   archive URL with {repo} / {ref}");
        out.println("       --seed-work-dir <dir>       keep extracted pickles here");
        out.println("       --seed-overwrite            re-acquire everything, ignoring what the");
        out.println("                                   store already holds");
        out.println("       --seed-force                publish a seed that would drop products");
        out.println("                                   the store holds (they are listed); one");
        out.println("                                   that yields nothing is never published");
        out.println("       --seed-dry-run              report without touching the store");
        out.println("       --codetables-dir <dir>      the folder of CDISC codetable mapping");
        out.println("                                   files read into the store's codetables");
        out.println("                                   (default: COREJ_CODETABLES_DIR /");
        out.println("                                   -Dcorej.codetablesDir; none: the existing");
        out.println("                                   store's codetables are carried forward,");
        out.println(
                "                                   --seed-overwrite drops them). Keep earlier");
        out.println("                                   editions in the folder: only editions");
        out.println("                                   dated on or before the bound CT apply.");
        out.println();
        out.println("External dictionaries:");
        out.println("       --dictionaries-dir <dir>    installed-dictionary store (default:");
        out.println("                                   COREJ_DICTIONARIES_DIR /");
        out.println("                                   -Dcorej.dictionariesDir / ./dictionaries)");
        out.println("       --meddra-version <v>  --whodrug-version <v>  --loinc-version <v>");
        out.println("       --medrt-version <v>   --unii-version <v>     --neoplasm-version <v>");
        out.println("       --hgnc-version <v>    --snomed-version-select <v>");
        out.println("                                   bind an installed dictionary version for");
        out.println("                                   this run. Precedence: these options, then");
        out.println("                                   the define.xml ExternalCodeList Version,");
        out.println("                                   then the store's selected-versions.json.");
        out.println(
                "                                   A version that is not installed SKIPs that");
        out.println(
                "                                   dictionary's rules (never a substitution).");
        out.println("       --install-dictionaries      install dictionaries into the store, then");
        out.println("                                   exit. With no inputs, downloads the");
        out.println("                                   credential-free MED-RT, UNII, neoplasm");
        out.println("                                   and HGNC (so does a bare --medrt/--unii/");
        out.println("                                   --neoplasm/--hgnc).");
        out.println("                                   Local vendor distributions:");
        out.println(
                "                                   --meddra <dir> --whodrug <dir> --loinc <dir>");
        out.println("                                   --medrt <dir> --unii <dir> --snomed <dir>");
        out.println("                                   --neoplasm <dir> --hgnc <dir>");
        out.println("                                   Writes house format 3 (code labels for");
        out.println(
                "                                   MedDRA / WHODrug, MedDRA LLT); warns about");
        out.println(
                "                                   older MedDRA / WHODrug files in the store.");
        out.println("       --set-default               rebind an existing manifest selection to");
        out.println("                                   the version being installed, also one");
        out.println("                                   already in the store (a deliberate act)");
        out.println("       --skip-installed            leave a type/version that is already in");
        out.println("                                   the store untouched (idempotent re-runs,");
        out.println("                                   e.g. a container entrypoint)");
        out.println("       --dry-run                   report what an install would write,");
        out.println("                                   writing nothing");
        out.println();
        out.println("Java-only extras:");
        out.println("       --rules-dir <dir>           rules directory");
        out.println("       --rules-file <file>         extra rule package file (repeatable)");
        out.println("       --runtime-report <file>     CSV file for per-(dataset, rule) runtime");
        out.println("                                   (default: <output>.runtime.csv; columns:");
        out.println("                                   domain,fileName,rowCount,columnCount,");
        out.println("                                   coreId,elapsedMs,status,violationCount)");
        out.println();
        out.println("  -h,  --help                      show this help");
        out.println();
        out.println("Remote mode (run the check on a remote REST service):");
        out.println("       --remote <baseUrl>          REST service base URL; same effect as");
        out.println(
                "                                   -Dcorej.remote.url. When set, the local data");
        out.println("                                   / define.xml / rules-file / -rd reference");
        out.println("                                   data are uploaded and the run executes");
        out.println("                                   server-side; the report is written to -o.");
        out.println("                                   (-d must be a local path.)");
        out.println("                                   -rd becomes a datasetFilter complement:");
        out.println("                                   its members are uploaded but never");
        out.println("                                   validated. With -ds the filter is");
        out.println("                                   -ds MINUS -rd — -rd always wins.");
        out.println("       --remote-user <user>        HTTP Basic user (-Dcorej.remote.user)");
        out.println(
                "       --remote-password <pass>    HTTP Basic password (-Dcorej.remote.password)");
        out.println("       --remote-token <token>      Bearer token (-Dcorej.remote.token); wins");
        out.println("                                   over basic auth when both are set");
        out.println();
        out.println("Authentication (CDISC Library, local mode):");
        out.println("  Set CDISC_API_KEY env var or -Dcdisc.library.api.key system property.");
        out.println("  Needed for --seed-cache-from-api only: validation, -vx included, reads the");
        out.println("  metadata store and never the live API.");
    }

    /** Parsed CLI arguments. */
    @Command(name = "CdiscValidate")
    static final class Args
    {

        @Option(names =
        {
                "-mp", "--metadata-products"
        }, split = ",",
                description = "Ordered CDISC Library products consulted for metadata, highest "
                        + "precedence first (e.g. adam/adamig-1-3,adam/adam-occds-1-1). A bare "
                        + "product id is accepted when unambiguous. Selects METADATA only - rules "
                        + "are selected by -rp / --rules-package. Default: the standards the "
                        + "selected rule packages declare.")
        List<String> metadataProducts = new ArrayList<>();

        @Option(names =
        {
                "-uc", "--use-case"
        }, description = "The run's use case, one code of letters (e.g. INDH, PROD, NONCLIN). "
                + "Rules whose Scope.Use_Case names only other use cases are not executed and "
                + "are reported SKIPPED; a rule naming none runs under every use case. The value "
                + "is also echoed as the report's TIG_Use_Case.")
        @Nullable
        String useCase;

        @Option(names =
        {
                "--define-first"
        }, description = "Prefer declared Define-XML class/subclass values (def:Class / "
                + "def:SubClass) over the column heuristics when determining a dataset's ADaM "
                + "data structure and subclass for Scope.Data_Structures / Scope.Subclasses "
                + "scoped rules. This is the DEFAULT since Fix #154, so the flag now only makes "
                + "it explicit; pass -Dcorej.defineFirst=false to get the old columns-first "
                + "behaviour, where the declaration is only a fallback. Sets the process-wide "
                + "corej.defineFirst property (Fix #119).")
        boolean defineFirst;

        @Option(names =
        {
                "-d", "--data"
        })
        @Nullable
        String data;

        @Option(names =
        {
                "-dxp", "--define-xml-path"
        })
        @Nullable
        String defineXmlPath;

        @Option(names =
        {
                "-dv", "--define-version"
        })
        @Nullable
        String defineVersion;

        @Option(names =
        {
                "-ct", "--controlled-terminology-package"
        })
        List<String> controlledTerminologyPackages = new ArrayList<>();

        @Option(names =
        {
                "-o", "--output"
        })
        @Nullable
        String output;

        @Option(names =
        {
                "-of", "--output-format"
        }, split = ",")
        Set<String> outputFormats = new LinkedHashSet<>();

        @Option(names =
        {
                "-mr", "--max-report-rows"
        })
        @Nullable
        Integer maxReportRows;

        @Option(names =
        {
                "-r", "--rules"
        })
        List<String> includeRules = new ArrayList<>();

        @Option(names =
        {
                "-er", "--exclude-rules"
        })
        List<String> excludeRules = new ArrayList<>();

        @Option(names =
        {
                "-ds", "--dataset"
        }, split = ",")
        Set<String> datasets = new LinkedHashSet<>();

        /**
         * {@code PLAN-corej-engine-cdash-metadata} P5 (C-17, CE-Q3 (a)): the run's dataset → CDISC
         * domain aliases, {@code NAME=DOMAIN}, repeatable — what
         * {@code StudyValidationParams#datasetDomainAliases()} carries.
         */
        @Option(names = "--dataset-domain",
                description = "Declare the CDISC domain of a dataset whose name is not its "
                        + "domain code and that has no DOMAIN column (e.g. --dataset-domain "
                        + "AE_EXPORT=AE); repeatable. A DOMAIN column and a Define-XML "
                        + "declaration win over it.")
        List<String> datasetDomains = new ArrayList<>();

        /**
         * {@code PLAN-corej-engine-cdash-scenarios} DS-D2 / DS-D5 (C-11): the run's declared
         * CDASHIG scenarios, {@code NAME=DOMAIN:SCENARIO}, repeatable — what
         * {@code StudyValidationParams#datasetCdashScenarios()} carries. Collected as given, not
         * into a map: a map kept the last of two declarations of one dataset silently, and the
         * builder now sees both and refuses them ({@code PLAN-corej-engine-cdash-scenarios} pack
         * review L1).
         */
        @Option(names = "--cdash-scenario",
                description = "Declare the CDASHIG scenario a dataset was collected in (e.g. "
                        + "--cdash-scenario LB=LB:\"Central Processing\"), split at the first "
                        + "':'; repeatable. A scenario the run's CDASHIG lacks, or another domain "
                        + "than the dataset's, aborts the run.")
        List<String> cdashScenarios = new ArrayList<>();

        /**
         * {@code PLAN-corej-engine-cdash-dates-scenarios} DS-D13 (C-8): the run's unknown-part
         * tokens of collected dates, {@code PART=TOKEN[,TOKEN…]}, repeatable — what
         * {@code StudyValidationParams#collectedDateTokens()} carries; a part not named keeps its
         * lenient default (DS-Q1 (a)).
         */
        @Option(names = "--date-unknown-token",
                description = "The run's tokens for an unknown day, month or year of a collected "
                        + "date read with format= (e.g. --date-unknown-token day=UN); "
                        + "repeatable: a part named again adds its tokens, and the tokens of a "
                        + "named part replace its defaults.")
        List<String> dateUnknownTokens = new ArrayList<>();

        /**
         * {@code PLAN-corej-engine-pack-l-gaps} P6 (G-511, EP-Q1 (a)): one table of the study's
         * twelve local-language month names, January first, comma-separated — repeatable, one table
         * each; what {@code CollectedDateTokens#monthNames()} carries.
         */
        @Option(names = "--date-month-names",
                description = "The study's 12 local-language month names, January first, read "
                        + "beside the English abbreviations (e.g. --date-month-names "
                        + "ENE,FEB,MAR,ABR,MAY,JUN,JUL,AGO,SEP,OCT,NOV,DIC); repeatable, one "
                        + "table each.")
        List<String> dateMonthNames = new ArrayList<>();

        /**
         * {@code PLAN-corej-engine-pack-l-gaps} P6 (G-511, EP-Q1 (a)): a collected-date layout the
         * study declares, read beside {@code DD-MON-YYYY} — repeatable; what
         * {@code CollectedDateTokens#layouts()} carries.
         */
        @Option(names = "--date-layout",
                description = "A collected-date layout the study declares (DD, MM or MON, and "
                        + "YYYY in any order between two separators of - / ., e.g. "
                        + "--date-layout DD.MM.YYYY), read beside DD-MON-YYYY; repeatable.")
        List<String> dateLayouts = new ArrayList<>();

        @Option(names =
        {
                "-rd", "--reference-data"
        })
        List<String> referenceData = new ArrayList<>();

        @Option(names =
        {
                "-ca", "--cache"
        })
        @Nullable
        String cache;

        @Option(names = "--seed-cache", arity = "0..1", fallbackValue = "",
                description = "Seed the unified metadata store from the Python engine's "
                        + "pickle cache, then exit. Optional value is the repository URI "
                        + "(default: " + HttpArchivePickleSource.DEFAULT_REPO_URI + "). Writes to "
                        + "-ca / --cache, else CDISC_METADATA_STORE / cdisc.metadata.store, else "
                        + "~/.cumbaDataBrowser/metadata-cache.zip.")
        @Nullable
        String seedCache;

        @Option(names = "--seed-cache-from-dir",
                description = "Seed from an existing pickle directory instead of downloading "
                        + "(mutually exclusive with the other seed sources).")
        @Nullable
        String seedCacheFromDir;

        @Option(names = "--seed-cache-from-api",
                description = "Seed from the live CDISC Library API instead of pickles — needs an "
                        + "API key (CDISC_API_KEY / cdisc.library.api.key); mutually exclusive "
                        + "with the other seed sources.")
        boolean seedCacheFromApi;

        /**
         * CTU-C1: the codetables-only update of an existing store, the fourth seed mode (the data
         * browser's "Seed from → Codetables folder only"). The folder is
         * {@code --codetables-dir}'s.
         */
        @Option(names = "--seed-codetables",
                description = "Update only the codetables of the existing metadata store from the "
                        + "codetables folder (--codetables-dir, COREJ_CODETABLES_DIR or "
                        + "-Dcorej.codetablesDir; required), then exit. Nothing else of the store "
                        + "changes and no source is read; --seed-dry-run applies. Mutually "
                        + "exclusive with the other seed sources.")
        boolean seedCodetables;

        @Option(names = "--seed-ref",
                description = "Branch, tag or commit to fetch; default is the repository's "
                        + "advertised default branch.")
        @Nullable
        String seedRef;

        @Option(names = "--seed-repo-path",
                description = "Path inside the repository holding the " + "*.pkl files (default: "
                        + HttpArchivePickleSource.DEFAULT_REPO_PATH + ").")
        @Nullable
        String seedRepoPath;

        @Option(names = "--seed-archive-url-template",
                description = "Archive URL template with {repo} and {ref} placeholders "
                        + "(default: " + HttpArchivePickleSource.DEFAULT_ARCHIVE_URL_TEMPLATE
                        + "). GitLab needs {repo}/-/archive/{ref}/x.tar.gz.")
        @Nullable
        String seedArchiveUrlTemplate;

        @Option(names = "--seed-work-dir",
                description = "Keep extracted pickles here instead of a deleted temp directory.")
        @Nullable
        String seedWorkDir;

        @Option(names = "--seed-overwrite",
                description = "Overwrite cache entries that already exist (default: skip them)."
                        + " A seed that would drop a product the store holds is refused.")
        boolean seedOverwrite;

        @Option(names = "--seed-dry-run",
                description = "Report what seeding would write without writing anything.")
        boolean seedDryRun;

        /**
         * SL-C12: publish a seed that would drop products the existing store holds (they are
         * listed). Overrides product loss only: never a seed that yields nothing, nor the engine's
         * refusal of a newer-format store ({@code --seed-overwrite} owns that).
         */
        @Option(names = "--seed-force",
                description = "With --seed-cache*: publish a seed even when the new store would no"
                        + " longer hold some of the products the existing store holds; they are"
                        + " listed. A seed that yields nothing is never published.")
        boolean seedForce;

        /**
         * G-350: the CDISC codetables folder a {@code --seed-cache*} or {@code --seed-codetables}
         * run reads into the store's codetables part. Resolved by
         * {@link CdiscValidate#codetablesDir}; meaningful only in a seed run (elsewhere it joins
         * the ignore note).
         */
        @Option(names = "--codetables-dir",
                description = "With --seed-cache / --seed-cache-from-dir / --seed-cache-from-api / "
                        + "--seed-codetables: the folder of CDISC codetable mapping files read into "
                        + "the store's codetables. Default: COREJ_CODETABLES_DIR, -Dcorej.codetablesDir, else "
                        + "none (the existing store's codetables are carried forward; "
                        + "--seed-overwrite drops them).")
        @Nullable
        String codetablesDir;

        @Option(names = "--rules-dir")
        @Nullable
        String rulesDir;

        @Option(names =
        {
                "-rp", "--rules-package"
        }, split = ",",
                description = "Rule packages to run, by short name (e.g. cdisc-adamig-1-3 for "
                        + "rules-cdisc-adamig-1-3.json). Comma-separated and/or repeatable. The "
                        + "rules- prefix and .json suffix are invariant. Unioned with "
                        + "--rules-file; together they replace the conventional "
                        + "family/standard/version selection.")
        List<String> rulesPackages = new ArrayList<>();

        @Option(names = "--rules-file")
        List<String> rulesFiles = new ArrayList<>();

        @Option(names = "--define-rules-dir")
        @Nullable
        String defineRulesDir;

        @Option(names = "--define-rules-file")
        List<String> defineRulesFiles = new ArrayList<>();

        /**
         * Which Define-XML rule families to validate against: the names the define corpus's
         * {@code packages.json} publishes (the shipped corpus: CDISC, PMDA), matched ignoring case.
         * Repeatable and MANDATORY for -vx: before 2026-09-01 an unspecified selection silently
         * meant "every rule of both sheets", which is a choice, not the absence of one. The version
         * half is taken from the document (override with -dv), so this is the only part the user
         * must state.
         */
        @Option(names = "--define-family", split = ",")
        List<String> defineFamilies = new ArrayList<>();

        @Option(names = "--runtime-report")
        @Nullable
        String runtimeReport;

        @Option(names = "--remote")
        @Nullable
        String remote;

        @Option(names = "--remote-user")
        @Nullable
        String remoteUser;

        @Option(names = "--remote-password")
        @Nullable
        String remotePassword;

        @Option(names = "--remote-token")
        @Nullable
        String remoteToken;

        @Option(names =
        {
                "-t", "--threads"
        })
        @Nullable
        String threadsRaw;

        /**
         * Per-rule findings cap (per dataset). Accepts a plain integer; for Python-CLI
         * compatibility a tuple form like {@code "(1000, True)"} is tolerated — the leading integer
         * is used, and a {@code False} flag (a cumulative cap this engine does not have) is
         * accepted with a stderr warning. {@code 0} means unlimited; a <b>negative</b> cap is a
         * usage error and never reaches the engine (2026-09-08 ruling —
         * {@code EngineLimits.resolve} would treat it as unlimited too, but a negative is far more
         * likely a typo than an intent). Null follows the engine default
         * ({@code -Dcorej.maxErrorsPerRule}, then {@code MAX_ERRORS_PER_RULE}, then 1000).
         */
        @Option(names =
        {
                "-me", "--max-errors-per-rule"
        }, description = "Max findings to materialise per rule (per dataset); extra violations are "
                + "counted but not listed. Default follows -Dcorej.maxErrorsPerRule, then "
                + "MAX_ERRORS_PER_RULE, then 1000 (local mode; --remote uses the server's "
                + "configured default); 0 = unlimited, a negative value is rejected.")
        @Nullable
        String maxErrorsRaw;

        /** Parsed {@link #maxErrorsRaw}; {@code null} = use the engine default. */
        @Nullable
        Integer maxErrorsPerRule;

        /**
         * The run's <b>severity threshold</b> (Plan C §3.4, ruling 4): the weakest check level to
         * evaluate. A rule's declared levels below it are not evaluated, and a rule whose every
         * declared level is below it is SKIPPED with that reason — never reported as a silent pass.
         *
         * <p>
         * Accepts {@code Reject} / {@code Error} / {@code Warning} / {@code Info},
         * case-insensitively. Null follows the engine default, {@code Warning} — so a default run
         * evaluates {@code Reject}+{@code Error}+{@code Warning} and excludes {@code Info}.
         * </p>
         *
         * <p>
         * ⚑ It is a <b>run</b> option and nothing else: the same value the REST
         * {@code CheckRunRequest.severityThreshold} field and the {@code .cdt} {@code #runLevel}
         * directive set. No rule package and no rule may carry one.
         * </p>
         */
        @Option(names =
        {
                "-sl", "--severity-level"
        }, description = "Weakest check level to evaluate: Reject, Error, Warning (default) or "
                + "Info. Levels below it are not evaluated; a rule with no level at or above it is "
                + "skipped with a stated reason.")
        @Nullable
        String severityLevelRaw;

        /** Parsed {@link #severityLevelRaw}; {@code null} = use the engine default (Warning). */
        net.cumba.datatable.report.@Nullable Severity severityThreshold;

        @Option(names =
        {
                "-h", "--help"
        }, usageHelp = true)
        boolean help;

        /**
         * Accepted-but-ignored Python-compat options, plus the removed {@code -dp}, bound here so
         * picocli does not reject them. {@code -dp} (an error) and the ignore note are handled in
         * {@link #parse} from the raw arguments, so this field is intentionally write-only.
         */
        @Option(names =
        {
                "-ft", "--filetype", "-ps", "--pool-size", "-l", "--log-level", "-rt",
                "--report-template", "-rr", "--raw-report", "--snomed-version", "--snomed-edition",
                "--snomed-url", "-lr", "--local-rules", "-cs", "--custom-standard", "-p",
                "--progress", "-jcf", "--jsonata-custom-functions", "-e", "--encoding", "-dp",
                "--dataset-path"
        }, hidden = true, arity = "0..1")
        List<String> compatSink = new ArrayList<>();

        // ------------------------------------------------------------------
        // External dictionaries (PLAN-dictionary-seeder Phase 6b)
        // ------------------------------------------------------------------

        /**
         * The installed dictionary store root: read by a validate run (carried per-run as
         * {@code StudyValidationParams#dictionariesDir()}, where
         * {@code DictionaryDirectoryResolver} gives it top precedence — above
         * {@code COREJ_DICTIONARIES_DIR} — and hard-errors if it does not exist), and the
         * created-if-missing install target of {@code --install-dictionaries}. Never smuggled
         * through the {@code corej.dictionariesDir} system property: the resolver ranks that BELOW
         * the environment variable, which every Docker image sets.
         */
        @Option(names = "--dictionaries-dir",
                description = "Installed-dictionary store root (validate mode: read; "
                        + "--install-dictionaries: created and written). Default: "
                        + "COREJ_DICTIONARIES_DIR, -Dcorej.dictionariesDir, then ./dictionaries.")
        @Nullable
        String dictionariesDir;

        @Option(names = "--install-dictionaries",
                description = "Install dictionaries into the store, then exit (standalone "
                        + "maintenance mode; no validation input is read). With no input options, "
                        + "downloads the credential-free MED-RT, UNII, neoplasm and HGNC; local "
                        + "vendor distributions come from --meddra/--whodrug/--loinc/--medrt/"
                        + "--unii/--snomed/--neoplasm/--hgnc.")
        boolean installDictionaries;

        @Option(names = "--set-default",
                description = "With --install-dictionaries: rebind the selection-manifest entry to "
                        + "the version being installed even when one already exists, also a "
                        + "version already in the store (default: an existing entry is left "
                        + "alone).")
        boolean setDefaultDictionaries;

        @Option(names = "--skip-installed",
                description = "With --install-dictionaries: leave a type whose resolved version "
                        + "is already in the store untouched instead of re-converting it — makes "
                        + "repeated installs (a container entrypoint's boot-time auto-convert) "
                        + "idempotent.")
        boolean dictSkipInstalled;

        @Option(names = "--dry-run",
                description = "With --install-dictionaries: acquire, convert and validate exactly "
                        + "as a real install, but write nothing.")
        boolean dictDryRun;

        /*
         * Raw vendor distribution directories — installer inputs ONLY (D1): meaningful with
         * --install-dictionaries and nowhere else. Promoted out of the compat sink, but in a
         * validate run they keep behaving exactly as before — accepted and reported in the
         * "ignoring unsupported options" note — so Python-CLI invocations are unaffected.
         * arity = "0..1" keeps the bare form legal (as it was in the sink); in install mode a
         * bare option means "requested, no path" and is reported as skipped.
         */

        @Option(names = "--meddra", arity = "0..1", fallbackValue = "",
                description = "MedDRA MedAscii distribution directory (install mode only).")
        @Nullable
        String meddraDir;

        @Option(names = "--whodrug", arity = "0..1", fallbackValue = "",
                description = "WHODrug B3-format distribution directory (install mode only).")
        @Nullable
        String whodrugDir;

        @Option(names = "--loinc", arity = "0..1", fallbackValue = "",
                description = "LOINC release directory (install mode only).")
        @Nullable
        String loincDir;

        @Option(names = "--medrt", arity = "0..1", fallbackValue = "",
                description = "MED-RT release directory (install mode only).")
        @Nullable
        String medrtDir;

        @Option(names = "--unii", arity = "0..1", fallbackValue = "",
                description = "FDA UNII records directory (install mode only).")
        @Nullable
        String uniiDir;

        @Option(names = "--snomed", arity = "0..1", fallbackValue = "",
                description = "Unpacked SNOMED CT release directory (install mode only; this "
                        + "design installs SNOMED from a local package — --snomed-url and "
                        + "--snomed-edition stay accepted-but-ignored).")
        @Nullable
        String snomedDir;

        @Option(names = "--neoplasm", arity = "0..1", fallbackValue = "",
                description = "SEND CT distribution directory for the neoplasm codelist (install "
                        + "mode only); bare, downloads it from NCI EVS.")
        @Nullable
        String neoplasmDir;

        @Option(names = "--hgnc", arity = "0..1", fallbackValue = "",
                description = "Directory holding genenames.org's hgnc_complete_set.txt (install "
                        + "mode only); bare, downloads it from genenames.org.")
        @Nullable
        String hgncDir;

        /*
         * Per-type version selection for a validate run (D6): the highest-precedence source,
         * above a define.xml ExternalCodeList/@Version, which is above the store's
         * selected-versions.json manifest. Strict (Q12): a requested version that is not
         * installed SKIPs that type's rules — never a silent substitution. SNOMED's option is
         * --snomed-version-select because --snomed-version is a Python-compat option (an API
         * version string) that stays accepted-but-ignored.
         */

        @Option(names = "--meddra-version",
                description = "Installed MedDRA version to bind for this run.")
        @Nullable
        String meddraVersion;

        @Option(names = "--whodrug-version",
                description = "Installed WHODrug version to bind for this run.")
        @Nullable
        String whodrugVersion;

        @Option(names = "--loinc-version",
                description = "Installed LOINC version to bind for this run.")
        @Nullable
        String loincVersion;

        @Option(names = "--medrt-version",
                description = "Installed MED-RT version to bind for this run.")
        @Nullable
        String medrtVersion;

        @Option(names = "--unii-version",
                description = "Installed UNII version to bind for this run.")
        @Nullable
        String uniiVersion;

        @Option(names = "--snomed-version-select",
                description = "Installed SNOMED version to bind for this run (--snomed-version is "
                        + "a Python-compat option and is ignored).")
        @Nullable
        String snomedVersionSelect;

        @Option(names = "--neoplasm-version",
                description = "Installed neoplasm-codelist version to bind for this run.")
        @Nullable
        String neoplasmVersion;

        @Option(names = "--hgnc-version",
                description = "Installed HGNC version (the yyyy-MM-dd of its newest "
                        + "date_modified) to bind for this run.")
        @Nullable
        String hgncVersion;

        /**
         * The requested dictionary versions, keyed by lower-cased house type — what
         * {@code StudyValidationParams#dictionaryVersions()} carries into the store's selection
         * (blank values contribute nothing).
         */
        Map<String, String> dictionaryVersions()
        {
            Map<String, String> out = new LinkedHashMap<>();
            putVersion(out, "meddra", meddraVersion);
            putVersion(out, "whodrug", whodrugVersion);
            putVersion(out, "loinc", loincVersion);
            putVersion(out, "medrt", medrtVersion);
            putVersion(out, "unii", uniiVersion);
            putVersion(out, "snomed", snomedVersionSelect);
            putVersion(out, "neoplasm", neoplasmVersion);
            putVersion(out, "hgnc", hgncVersion);
            return out;
        }


        private static void putVersion(Map<String, String> aMap, String aType,
                @Nullable String aVersion)
        {
            if (aVersion != null && !aVersion.isBlank())
            {
                aMap.put(aType, aVersion);
            }
        }


        /**
         * The raw-distribution inputs for install mode, keyed by house type, in a fixed install
         * order. An empty-string value means the type was requested with no path (bare option) —
         * install mode reports it as skipped.
         */
        Map<String, String> installerInputs()
        {
            Map<String, String> out = new LinkedHashMap<>();
            putInput(out, "meddra", meddraDir);
            putInput(out, "whodrug", whodrugDir);
            putInput(out, "loinc", loincDir);
            putInput(out, "medrt", medrtDir);
            putInput(out, "unii", uniiDir);
            putInput(out, "snomed", snomedDir);
            putInput(out, "neoplasm", neoplasmDir);
            putInput(out, "hgnc", hgncDir);
            return out;
        }


        private static void putInput(Map<String, String> aMap, String aType, @Nullable String aDir)
        {
            if (aDir != null)
            {
                aMap.put(aType, aDir);
            }
        }

        /**
         * {@code -vx / --validate-xml} — promoted from the accepted-but-ignored compat sink into a
         * real local-mode flag (plan §1 / §3.6, Phase 7). When enabled it runs the standalone
         * Define-XML conformance validator on the {@code -dxp} define.xml and writes its JSON
         * report to {@code <output-base>.define.json}, alongside the normal data-validation report.
         *
         * <p>
         * Python-CLI invocation-compatible: the Python tool takes a {@code y|n} value, so this
         * option accepts {@code -vx} bare (via {@code fallbackValue}) or
         * {@code -vx y|yes|n|no|...}; presence enables it unless the value is an explicit falsey
         * token. Parsed into {@link #validateXml} in {@link #parse}.
         * </p>
         */
        @Option(names =
        {
                "-vx", "--validate-xml"
        }, arity = "0..1", fallbackValue = "y")
        @Nullable
        String validateXmlRaw;

        /** Parsed {@link #validateXmlRaw}: {@code true} when {@code -vx} is present and truthy. */
        boolean validateXml;

        /** Rule worker threads; parsed from {@link #threadsRaw} in {@link #parse}. */
        int ruleThreads = 1;

        /** Accepted-but-ignored option names (for the one-time note). Excludes -dp (an error). */
        private static final Set<String> IGNORED_NAMES = Set.of("-ft", "--filetype", "-ps",
                "--pool-size", "-l", "--log-level", "-rt", "--report-template", "-rr",
                "--raw-report", "--snomed-version", "--snomed-edition", "--snomed-url", "-lr",
                "--local-rules", "-cs", "--custom-standard", "-p", "--progress", "-jcf",
                "--jsonata-custom-functions", "-e", "--encoding");

        /**
         * Installer-input options (D1): real options now, but meaningful only with
         * {@code --install-dictionaries} — outside install mode they join the ignore note, keeping
         * the pre-promotion behaviour (and Python-CLI compatibility) bit-for-bit.
         */
        private static final Set<String> INSTALLER_INPUT_NAMES = Set.of("--meddra", "--whodrug",
                "--loinc", "--medrt", "--unii", "--snomed", "--neoplasm", "--hgnc");

        /**
         * Install-mode modifiers that are silent no-ops in a validate run — joined to the ignore
         * note there so the operator is told (the third such flag, {@code --dry-run}, is instead a
         * usage error outside install mode: its universal meaning is "write nothing").
         */
        private static final Set<String> INSTALL_MODE_MODIFIER_NAMES = Set.of("--set-default",
                "--skip-installed");

        /**
         * Seed-mode inputs that are silent no-ops outside a {@code --seed-cache*} run (G-350) —
         * joined to the ignore note there, so {@code --codetables-dir} on a validate run does not
         * read as having loaded anything (the codetables are read at seed time only), nor
         * {@code --seed-force} as having forced anything (SL-C6).
         */
        private static final Set<String> SEED_MODE_MODIFIER_NAMES = Set.of("--codetables-dir",
                "--seed-force");

        /**
         * The options of a {@code --seed-cache*} run that a {@code --seed-codetables} run has no
         * use for (CTU-C1): it reads no source, and it publishes the store's own products — joined
         * to the ignore note there.
         */
        private static final Set<String> SEED_SOURCE_NAMES = Set.of("--seed-ref",
                "--seed-repo-path", "--seed-archive-url-template", "--seed-work-dir",
                "--seed-force");

        /**
         * The per-type version-<em>selection</em> options (D6): meaningful in a validate run,
         * silent no-ops in the two standalone maintenance modes — joined to the ignore note there,
         * so {@code --install-dictionaries --meddra-version 27.0} does not read as having bound
         * anything.
         */
        private static final Set<String> VERSION_SELECT_NAMES = Set.of("--meddra-version",
                "--whodrug-version", "--loinc-version", "--medrt-version", "--unii-version",
                "--snomed-version-select", "--neoplasm-version", "--hgnc-version");

        static Args parse(String[] argv)
        {
            return parse(argv, System.err);
        }


        static Args parse(String[] argv, PrintStream err)
        {
            Args a = new Args();
            // Removed options error BEFORE picocli parses (and regardless of -h, matching the
            // old parser). Scanning here rather than after the parse is what lets a removed
            // option name its replacement at all: once -s / -v / -f no longer exist, picocli
            // would simply report "Unknown option", which tells the user nothing about -rp.
            // ⚑ The historical reason was narrower — POSIX clustering resolved "-ss" as "-s s"
            // and "-sdtmv" as "-s dtmv", producing a misleading "duplicated --standard". That
            // specific hazard died with -s itself; the scan survives for the message quality.
            boolean mpTyped = false;
            for (String token : argv)
            {
                String name = optionName(token);
                if ("-dp".equals(name) || "--dataset-path".equals(name))
                {
                    throw new UsageException("-dp / --dataset-path was removed in favour of "
                            + "-d / --data which now accepts any library shape (directory, single "
                            + "file, or URI). Pass your dataset file via -d.");
                }
                if ("-s".equals(name) || "--standard".equals(name))
                {
                    throw new UsageException("-s / --standard was removed. Rules are selected by "
                            + "package: -rp / --rules-package (e.g. -rp cdisc-sdtmig-3-4). The "
                            + "package declares the CDISC Library standard it runs against.");
                }
                if ("-v".equals(name) || "--version".equals(name))
                {
                    throw new UsageException("-v / --version was removed. Rules are selected by "
                            + "package: -rp / --rules-package (e.g. -rp cdisc-sdtmig-3-4), and the "
                            + "version is part of the package name.");
                }
                if ("-f".equals(name) || "--family".equals(name))
                {
                    throw new UsageException("-f / --family was removed. The family is part of the "
                            + "package name: -rp cdisc-sdtmig-3-4, -rp fda-sdtmig-3-4. Name each "
                            + "package you want (comma-separated or repeated).");
                }
                if ("-ss".equals(name) || "--substandard".equals(name))
                {
                    throw new UsageException("-ss / --substandard was removed. Declare the "
                            + "metadata products directly via -mp / --metadata-products "
                            + "(e.g. -mp tig/1-0/adam).");
                }
                if ("-sdtmv".equals(name) || "--sdtm-version".equals(name))
                {
                    throw new UsageException("-sdtmv / --sdtm-version was removed. Declare the "
                            + "companion SDTM product via -mp / --metadata-products "
                            + "(e.g. -mp sdtmig/3-3).");
                }
                if ("-mp".equals(name) || "--metadata-products".equals(name))
                {
                    mpTyped = true;
                }
            }
            ParseResult pr;
            try
            {
                pr = new CommandLine(a).parseArgs(argv);
            }
            catch (CommandLine.UnmatchedArgumentException e)
            {
                throw new UsageException("Unknown option: " + String.join(", ", e.getUnmatched()),
                        e);
            }
            catch (CommandLine.MissingParameterException e)
            {
                throw new UsageException("Missing value for an option: " + e.getMessage(), e);
            }
            catch (CommandLine.ParameterException e)
            {
                String message = e.getMessage();
                throw new UsageException(message != null ? message : "invalid argument", e);
            }

            if (a.help)
            {
                return a;
            }

            // --dry-run means "write nothing" everywhere it exists; here it exists only for
            // --install-dictionaries. Accepting it on a validate run — which then writes a full
            // report — would invert the flag's universal meaning, so the combination is rejected
            // rather than noted-and-ignored.
            if (a.dictDryRun && !a.installDictionaries)
            {
                throw new UsageException("--dry-run is only meaningful with "
                        + "--install-dictionaries; a validate run always writes its report. "
                        + "Add --install-dictionaries, or drop --dry-run.");
            }

            // -o names the report file (its stem for every format). A root has no file name, so
            // "-o /" used to write ".json" and ".runtime.csv" into the working directory; "-o ."
            // wrote "<cwd>/..json", "-o out/.json" (an empty stem) "<parent>/out.json", and a
            // blank "-o" (once skipped here) "<parent of cwd>/<cwd-name>.json" - paths nobody
            // named. Refused here, before a local run AND before a remote request.
            if (a.output != null && !namesAFile(a.output))
            {
                throw new UsageException(outputRefusal(a.output));
            }

            // A typed -mp that names nothing must not be silently equivalent to omitting it -
            // the run would otherwise fall back to the -s/-v-implied product with no message.
            // Blank tokens between commas ("a,,b") are dropped; a declaration left with no
            // token at all is a usage error (fail early, matching an unresolvable token).
            a.metadataProducts.removeIf(String::isBlank);
            if (mpTyped && a.metadataProducts.isEmpty())
            {
                throw new UsageException("-mp / --metadata-products was given but names no "
                        + "product. Give at least one product key (e.g. adam/adamig-1-3), or "
                        + "omit the flag to run with the standards the selected rule packages "
                        + "declare.");
            }

            // PLAN-use-case-scope-filter T1-3: trim, blank = none, and anything that is not ONE
            // code fails here — before a local run AND before a remote request is built, so both
            // paths reject it alike. "-uc 'INDH, PROD'" used to reach the engine as one code and
            // would now exclude every rule that declares a use case.
            // P5 (C-17): a malformed --dataset-domain fails here, before a local run AND before a
            // remote request, with the parameter's own message (blank name or domain, two
            // domains for one dataset)
            try
            {
                // CDC-D9: the engine's own parser of the raw declarations (every repetition
                // kept, so one dataset declared with two domains is refused)
                StudyValidationParams.builder().datasetDomainAliasDeclarations(a.datasetDomains);
            }
            catch (IllegalArgumentException e)
            {
                throw new UsageException("--dataset-domain: " + e.getMessage(), e);
            }
            // DS-D2 (C-11): a malformed --cdash-scenario (no ':', a blank part, two scenarios for
            // one dataset) fails here, before a local run AND before a remote request
            try
            {
                StudyValidationParams.builder().datasetCdashScenarioDeclarations(a.cdashScenarios);
            }
            catch (IllegalArgumentException e)
            {
                throw new UsageException("--cdash-scenario: " + e.getMessage(), e);
            }
            // DS-D13 (C-8): a malformed --date-unknown-token fails here, before a local run AND
            // before a remote request (an unknown part, a token holding a separator)
            try
            {
                collectedDateTokens(a.dateUnknownTokens);
            }
            catch (IllegalArgumentException e)
            {
                throw new UsageException("--date-unknown-token: " + e.getMessage(), e);
            }
            // P6 (G-511): a malformed month table or layout fails here too, before a local run AND
            // before a remote request (a table of another size, a name naming two months, a layout
            // outside the vocabulary, a token holding a declared layout's separator)
            try
            {
                collectedDateConvention(a);
            }
            catch (IllegalArgumentException e)
            {
                throw new UsageException(
                        (a.dateLayouts.isEmpty() ? "--date-month-names"
                                : a.dateMonthNames.isEmpty() ? "--date-layout"
                                        : "--date-month-names / --date-layout")
                                + ": " + e.getMessage(),
                        e);
            }

            a.useCase = StudyValidationParams.normalizeUseCase(a.useCase);
            if (a.useCase != null && !StudyValidationParams.isWellFormedUseCase(a.useCase))
            {
                throw new UsageException(
                        "-uc / --use-case: " + StudyValidationParams.useCaseError(a.useCase));
            }

            if (a.threadsRaw != null)
            {
                try
                {
                    a.ruleThreads = Integer.parseInt(a.threadsRaw.trim());
                }
                catch (NumberFormatException nfe)
                {
                    throw new UsageException(
                            "--threads expects a positive integer, got: " + a.threadsRaw, nfe);
                }
                if (a.ruleThreads < 1)
                {
                    throw new UsageException("--threads must be >= 1 (got " + a.ruleThreads + ")");
                }
            }

            if (a.severityLevelRaw != null)
            {
                a.severityThreshold = net.cumba.datatable.report.Severity
                        .parseOrNull(a.severityLevelRaw);
                if (a.severityThreshold == null
                        || a.severityThreshold == net.cumba.datatable.report.Severity.NOTICE)
                {
                    throw new UsageException("--severity-level expects one of Reject, Error, "
                            + "Warning, Info — got: " + a.severityLevelRaw);
                }
            }

            if (a.maxErrorsRaw != null)
            {
                // The WHOLE token must be an integer, or the Python-CLI tuple form "(N, bool)".
                // This used to be a find() over "-?\\d+", which scans ANYWHERE in the string: a
                // typo'd "--max-errors-per-rule v2.1" silently capped at 2, and "(-3, True)" was
                // accepted as -3. The cap changes how many findings per rule are materialised, so
                // a mistyped value is a RESULT change, not a cosmetic one — it fails loudly.
                // C2-06: the parens must be BALANCED and the tuple's second element must be a
                // Python bool. "^\\(?…\\)?$" made each paren independently optional, so "(5",
                // "5)" and "(5, True" were read as 5, and "[A-Za-z]+" accepted "(5, banana)".
                Matcher m = Pattern
                        .compile("^(?:(-?\\d+)"
                                + "|\\(\\s*(-?\\d+)\\s*(?:,\\s*([Tt]rue|[Ff]alse)\\s*)?\\))$")
                        .matcher(a.maxErrorsRaw.trim());
                if (!m.matches())
                {
                    throw new UsageException("--max-errors-per-rule expects an integer or the "
                            + "Python-CLI \"(N, bool)\" tuple form, got: " + a.maxErrorsRaw);
                }
                int cap;
                try
                {
                    cap = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2));
                }
                catch (NumberFormatException _)
                {
                    throw new UsageException("--max-errors-per-rule is out of range for a 32-bit "
                            + "integer, got: " + a.maxErrorsRaw);
                }
                if (cap < 0)
                {
                    throw new UsageException("--max-errors-per-rule must not be negative (a "
                            + "negative cap has no meaning), got: " + a.maxErrorsRaw);
                }
                a.maxErrorsPerRule = cap;
                // PLAN-report-conformance-fields T1-3 (owner: warn, keep accepting). The tuple's
                // boolean asked the Python CLI for a per-dataset cap (True) or a cumulative one
                // (False). This engine's cap is ALWAYS per rule and dataset, so "False" is a
                // request it cannot honour; it is accepted for script compatibility and said so,
                // because the report will state Issue_Limit_Per_Dataset: "True" for the run.
                // Only for a FINITE cap: "(0, False)" asks for no cap at all, and there is
                // nothing to warn about (review L1). A negative cap never gets here.
                String tupleFlag = m.group(3);
                if (cap > 0 && tupleFlag != null
                        && "false".equals(tupleFlag.toLowerCase(Locale.ROOT)))
                {
                    err.println("Warning: --max-errors-per-rule " + a.maxErrorsRaw.trim()
                            + " asks for a cumulative (across-datasets) cap, which this engine "
                            + "does not have; the cap is applied per rule and dataset, and the "
                            + "report says so (Issue_Limit_Per_Dataset: True).");
                }
            }

            // Cache seeding and dictionary installation are standalone maintenance modes: they
            // read no study and target no standard, so the validation-input requirements below
            // do not apply to them.
            boolean seeding = a.seedCache != null || a.seedCacheFromDir != null
                    || a.seedCacheFromApi || a.seedCodetables;
            boolean installing = a.installDictionaries;
            if (!seeding && !installing && a.data == null && a.defineXmlPath == null)
            {
                throw new UsageException("One of --data or --define-xml-path is required");
            }
            // V4 (review R-7): a run selected ONLY by --rules-file has no CDISC Library
            // standard to resolve metadata against — a custom rules file declares no
            // standards and matches no manifest entry — so without -mp it is certain to
            // fail deep inside the run. Fail here, at parse time, naming the flag that
            // fixes it.
            if (!seeding && !installing && !a.rulesFiles.isEmpty() && a.rulesPackages.isEmpty()
                    && a.metadataProducts.isEmpty())
            {
                throw new UsageException("--rules-file without a rules package requires "
                        + "-mp / --metadata-products: a custom rules file declares no CDISC "
                        + "Library standard, so the run would have no metadata to validate "
                        + "against. Name the product(s) to use (e.g. -mp sdtmig/3-4), or "
                        + "select a bundled package with -rp / --rules-package.");
            }
            if (a.validateXmlRaw != null)
            {
                a.validateXml = isValidateXmlEnabled(a.validateXmlRaw);
            }
            if (a.validateXml && a.defineXmlPath == null)
            {
                throw new UsageException("-vx / --validate-xml requires -dxp / --define-xml-path "
                        + "(the define.xml to validate for conformance)");
            }
            // Local mode only: --remote ignores -vx entirely and says so, so demanding a family
            // for a run that will never use one would replace that note with a usage error.
            if (a.validateXml && a.remote == null && a.defineFamilies.isEmpty())
            {
                throw new UsageException("-vx / --validate-xml requires --define-family: name the"
                        + " Define-XML rule family(ies) to validate against, from the families the"
                        + " define corpus's packages.json publishes (the shipped corpus: CDISC,"
                        + " PMDA). There is deliberately no default — running every family is a"
                        + " choice, and it used to be made silently.");
            }
            // The allowlist IS the registry: a format is supported exactly when a writer module on
            // the classpath registered it (Fix #224). Nothing here is hard-coded, so adding a
            // writer module adds a legal -of value with no CLI edit.
            List<String> unsupportedFormats = a.outputFormats.stream()
                    .filter(f -> REPORT_MANAGER.findReportFormat(canonicalFormat(f)) == null)
                    .toList();
            if (!unsupportedFormats.isEmpty())
            {
                throw new UsageException(
                        "Only --output-format " + String.join(", ", supportedFormatNames())
                                + " are supported by this tool (got "
                                + String.join(",", a.outputFormats) + ")");
            }

            boolean maintenance = a.installDictionaries || seeding;
            List<String> ignoredUsed = pr.originalArgs().stream().map(Args::optionName)
                    .filter(n -> IGNORED_NAMES.contains(n)
                            || (!a.installDictionaries && INSTALLER_INPUT_NAMES.contains(n))
                            || (!a.installDictionaries && INSTALL_MODE_MODIFIER_NAMES.contains(n))
                            || (maintenance && VERSION_SELECT_NAMES.contains(n))
                            || (!seeding && SEED_MODE_MODIFIER_NAMES.contains(n))
                            || (a.seedCodetables && SEED_SOURCE_NAMES.contains(n)))
                    .distinct().toList();
            if (!ignoredUsed.isEmpty())
            {
                err.println(
                        "Note: ignoring unsupported options: " + String.join(", ", ignoredUsed));
            }
            return a;
        }


        private static String optionName(String token)
        {
            if (token == null || !token.startsWith("-"))
            {
                return token;
            }
            int eq = token.indexOf('=');
            return eq > 0 ? token.substring(0, eq) : token;
        }


        /**
         * Interprets the {@code -vx / --validate-xml} value (Python-CLI {@code y|n} compatibility).
         * A bare {@code -vx} yields the {@code fallbackValue} {@code "y"}; presence enables the
         * flag unless the value is an explicit falsey token ({@code n|no|false|0|f}).
         */
        private static boolean isValidateXmlEnabled(String raw)
        {
            String v = raw.trim().toLowerCase(Locale.ROOT);
            return !("n".equals(v) || "no".equals(v) || "false".equals(v) || "0".equals(v)
                    || "f".equals(v));
        }
    }

    /**
     * The run's unknown-part tokens from {@code --date-unknown-token PART=TOKEN[,TOKEN…]}: each
     * named part's comma-separated tokens replace its default (an empty value leaves the part
     * without an unknown token); the parts not named keep the lenient defaults (DS-Q1 (a)). A part
     * named again ADDS its tokens — a part's tokens are a set, matched by part name ignoring case
     * as the engine reads it (E9b T2 review L2: picocli's map option kept only the last value).
     *
     * @param declarations
     *            the {@code PART=TOKEN[,TOKEN…]} values as given ({@code PART} alone: no token)
     * @return the token sets
     * @throws IllegalArgumentException
     *             for an unknown part or an unusable token
     */
    static net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDateTokens(
            List<String> declarations)
    {
        net.cumba.corej.core.expr.eval.CollectedDateTokens tokens = net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT;
        for (Map.Entry<String, Set<String>> e : declaredUnknownTokens(declarations).entrySet())
        {
            tokens = tokens.with(e.getKey(), e.getValue());
        }
        return tokens;
    }


    /**
     * The {@code --date-unknown-token PART=TOKEN[,TOKEN…]} declarations merged per part: the part
     * name stripped and lower-cased, a part named again adding its tokens, each part's tokens an
     * ordered set without blanks (an empty value: the part declares none). It serves both the local
     * run ({@link #collectedDateTokens}) and the {@code --remote} request's
     * {@code collectedDates.unknownTokens} ({@code PLAN-feature-remote-collected-date-convention}
     * P4), so the two read one declaration alike. The part names are not checked here — the
     * engine's {@code CollectedDateTokens.with} refuses an unknown one.
     *
     * @param declarations
     *            the {@code PART=TOKEN[,TOKEN…]} values as given ({@code PART} alone: no token)
     * @return part → its tokens, in the order first named
     */
    static Map<String, Set<String>> declaredUnknownTokens(List<String> declarations)
    {
        Map<String, Set<String>> byPart = new LinkedHashMap<>();
        for (String d : declarations)
        {
            int eq = d.indexOf('=');
            String part = (eq < 0 ? d : d.substring(0, eq)).strip();
            Set<String> words = byPart.computeIfAbsent(part.toLowerCase(Locale.ROOT),
                    _ -> new LinkedHashSet<>());
            for (String w : (eq < 0 ? "" : d.substring(eq + 1)).split(",", -1))
            {
                if (!w.isBlank())
                {
                    words.add(w);
                }
            }
        }
        return byPart;
    }


    /**
     * The run's collected-date convention ({@code PLAN-corej-engine-pack-l-gaps} P6, G-511, EP-Q1
     * (a)): the unknown-part tokens of {@code --date-unknown-token}, then each
     * {@code --date-month-names} table and each {@code --date-layout}, in the order given.
     *
     * @param a
     *            the parsed arguments
     * @return the convention {@code StudyValidationParams#collectedDateTokens()} carries
     * @throws IllegalArgumentException
     *             for an unusable token, table or layout, or a declaration that would make the
     *             reader guess
     */
    static net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDateConvention(Args a)
    {
        net.cumba.corej.core.expr.eval.CollectedDateTokens convention = collectedDateTokens(
                a.dateUnknownTokens);
        for (String table : a.dateMonthNames)
        {
            // one occurrence is one table: split here, never by picocli, which would run the
            // tables of two occurrences together
            convention = convention.withMonthNames(List.of(table.split(",", -1)));
        }
        for (String layout : a.dateLayouts)
        {
            convention = convention.withLayout(layout);
        }
        return convention;
    }

    static final class UsageException extends RuntimeException
    {

        private static final long serialVersionUID = 1L;

        UsageException(String message)
        {
            super(message);
        }


        UsageException(String message, Throwable cause)
        {
            super(message, cause);
        }
    }
}
