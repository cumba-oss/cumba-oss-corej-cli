package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link CdiscValidate#mainExitCode(String[])} and {@link CdiscValidate#loadLoggingConfiguration} —
 * everything {@code main} does except {@code System.exit} (F65, Wf-P1).
 *
 * <p>
 * The shipped {@code logging.properties} and this module's {@code logging-test.properties} differ
 * in exactly one observable value: the root console handler's level (INFO shipped, WARNING in
 * tests). That is how these cases see whether the shipped configuration was read. Reading one
 * resets the whole JVM's logging, so every case puts the test configuration back afterwards — with
 * {@code System.err} restored first, because a console handler binds to whatever {@code System.err}
 * is when it is created.
 * </p>
 */
@org.junit.jupiter.api.extension.ExtendWith(WorkingDirectoryStaysCleanExtension.class)
@org.junit.jupiter.api.extension.ExtendWith(HomeStaysCleanExtension.class)
class CdiscValidateMainTest
{

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private PrintStream originalOut;

    private PrintStream originalErr;

    @BeforeEach
    void captureTheProcessStreams()
    {
        originalOut = System.out;
        originalErr = System.err;
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
    }


    @AfterEach
    void restoreTheStreamsThenTheTestLoggingConfiguration() throws IOException
    {
        System.setOut(originalOut);
        System.setErr(originalErr);
        LogManager.getLogManager().readConfiguration();
    }


    /**
     * The level of the root logger's console handler, the one value the two configurations differ
     * in.
     */
    private static Level rootConsoleLevel()
    {
        List<Handler> consoles = Arrays.stream(Logger.getLogger("").getHandlers())
                .filter(ConsoleHandler.class::isInstance).toList();
        assertEquals(1, consoles.size(), "one root console handler: " + consoles);
        return consoles.get(0).getLevel();
    }


    /**
     * {@code mainExitCode} reads the shipped logging configuration and hands back the exit code of
     * the run — here a usage error, so a seam that answered a constant 0 would be caught.
     */
    @Test
    void mainExitCode_readsTheShippedLoggingConfigurationAndReturnsTheRunsExitCode()
        throws Exception
    {
        assertEquals(Level.WARNING, rootConsoleLevel(),
                "precondition: the test configuration (logging-test.properties) is in force");

        int rc = CdiscValidate.mainExitCode(new String[]
        {
                "--totally-bogus"
        });

        assertEquals(2, rc, "an unrecognised option is a usage error, exit 2");
        String stderr = err.toString(StandardCharsets.UTF_8);
        assertTrue(stderr.contains("Unknown option: --totally-bogus"), stderr);
        assertTrue(stderr.contains("Usage: CdiscValidate [options]"), stderr);
        assertEquals(Level.INFO, rootConsoleLevel(),
                "the shipped logging.properties (console handler at INFO) must have been read");
    }


    /**
     * {@code mainExitCode} maps the store's default tier onto {@code <user.home>/.cumbaDataBrowser}
     * before the run (PLAN-feature-profile-directory 2.4, PD-Q4), and only that tier.
     */
    @Test
    void mainExitCode_mapsTheStoresDefaultTierOntoTheHomeStoreFirst() throws Exception
    {
        String key = net.cumba.datatable.metadatacache.MetadataCacheLocator.SP_METADATA_STORE_DEFAULT;
        String saved = System.getProperty(key);
        try
        {
            System.clearProperty(key);

            CdiscValidate.mainExitCode(new String[]
            {
                    "--totally-bogus"
            });

            assertEquals(
                    java.nio.file.Path.of(System.getProperty("user.home"))
                            .resolve(".cumbaDataBrowser").resolve("metadata-cache.zip").toString(),
                    System.getProperty(key));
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


    /** No configuration resource is no configuration change and no warning. */
    @Test
    void loadLoggingConfiguration_withNoStreamChangesNothing()
    {
        ByteArrayOutputStream warnings = new ByteArrayOutputStream();

        CdiscValidate.loadLoggingConfiguration(null,
                new PrintStream(warnings, true, StandardCharsets.UTF_8));

        assertEquals("", warnings.toString(StandardCharsets.UTF_8));
        assertEquals(Level.WARNING, rootConsoleLevel(), "the configuration in force is kept");
    }


    /**
     * A configuration that cannot be read is not fatal: one warning line naming the cause, and no
     * exception.
     */
    @Test
    void loadLoggingConfiguration_anUnreadableConfigurationIsOneWarningLine()
    {
        ByteArrayOutputStream warnings = new ByteArrayOutputStream();
        // Ownership passes to loadLoggingConfiguration, which closes it in its own
        // try-with-resources.
        @SuppressWarnings("PMD.CloseResource")
        InputStream unreadable = new InputStream()
        {

            @Override
            public int read() throws IOException
            {
                throw new IOException("the configuration's disk went away");
            }


            @Override
            public int read(byte[] aBuffer, int aOffset, int aLength) throws IOException
            {
                return read();
            }
        };

        CdiscValidate.loadLoggingConfiguration(unreadable,
                new PrintStream(warnings, true, StandardCharsets.UTF_8));

        assertEquals(
                "Warning: failed to load logging.properties: the configuration's disk went "
                        + "away" + System.lineSeparator(),
                warnings.toString(StandardCharsets.UTF_8));
    }
}
