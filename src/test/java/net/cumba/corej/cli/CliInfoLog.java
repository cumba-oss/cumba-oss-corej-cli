package net.cumba.corej.cli;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Collects the INFO-and-above records of {@link CdiscValidate}'s logger, formatted, for the life of
 * one run. The CLI logs through {@code java.lang.System.Logger}, which the JDK backs with
 * {@code java.util.logging}; the logger is held here for the whole capture, so the
 * {@code LogManager}'s weak reference cannot drop the handler mid-run.
 */
final class CliInfoLog implements AutoCloseable
{

    private final Logger logger = Logger.getLogger(CdiscValidate.class.getName());

    private final Level previousLevel = logger.getLevel();

    private final List<String> lines = Collections.synchronizedList(new ArrayList<>());

    private final Handler handler = new Handler()
    {

        @Override
        public void publish(LogRecord aRecord)
        {
            if (aRecord.getLevel().intValue() >= Level.INFO.intValue())
            {
                lines.add(MessageFormat.format(String.valueOf(aRecord.getMessage()),
                        aRecord.getParameters()));
            }
        }


        @Override
        public void flush()
        {
            // nothing buffered
        }


        @Override
        public void close()
        {
            // nothing to release
        }
    };

    CliInfoLog()
    {
        handler.setLevel(Level.ALL);
        logger.addHandler(handler);
        logger.setLevel(Level.INFO);
    }


    /** The records captured so far, formatted, in order. */
    List<String> lines()
    {
        synchronized (lines)
        {
            return List.copyOf(lines);
        }
    }


    @Override
    public void close()
    {
        logger.removeHandler(handler);
        logger.setLevel(previousLevel);
    }
}
