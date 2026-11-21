package net.cumba.corej.cli;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/**
 * A download body whose every read is bounded by a stall (the meta repository's
 * {@code .claude/docs/bounded-waits.md}; PLAN-bugfix-bounded-product-waits W95): when a read gets
 * nothing within the stall, an alarm closes the HTTP client's body stream under it, which ends the
 * blocked read, and the read fails with a {@link SocketTimeoutException} naming the URI (without
 * its user info) and the bound in milliseconds. The bound is per read, so a body that keeps moving
 * is never cut, however long it takes; the time between two reads is the caller's and is not
 * bounded.
 * <p>
 * Before, the body was read with no bound: a server (or a middlebox) that sent the head and then
 * nothing held the reading thread for ever. The request timeout does not help - it ends with the
 * head. This is this component's own copy of the shape of {@code cumba-web-api}'s
 * {@code JdkHttpTransport.IdleTimeoutInputStream} (per component, no shared wait utility).
 * </p>
 */
final class StallBoundedInputStream extends FilterInputStream
{

    /**
     * Ends stalled reads: one daemon thread, started on the first alarm and ended when no alarm is
     * pending for a while.
     */
    private static final ScheduledThreadPoolExecutor WATCHDOG = createWatchdog();

    /** The production alarms: the shared watchdog. */
    static final AlarmScheduler ALARMS = (aAlarm, aDelay) -> WATCHDOG.schedule(aAlarm,
            aDelay.toNanos(), TimeUnit.NANOSECONDS);

    private final URI uri;

    private final Duration stall;

    private final AlarmScheduler alarms;

    private volatile boolean stalled;

    /**
     * Wraps a body on the shared watchdog.
     *
     * @param aIn
     *            the body as the HTTP client hands it out.
     * @param aUri
     *            what is downloaded, for the message.
     * @param aStall
     *            how long one read may get nothing; positive.
     */
    StallBoundedInputStream(InputStream aIn, URI aUri, Duration aStall)
    {
        this(aIn, aUri, aStall, ALARMS);
    }


    /**
     * Wraps a body.
     *
     * @param aIn
     *            the body as the HTTP client hands it out.
     * @param aUri
     *            what is downloaded, for the message.
     * @param aStall
     *            how long one read may get nothing; positive.
     * @param aAlarms
     *            schedules the alarm of each read (a test's own, to fire it at an exact moment).
     * @throws IllegalArgumentException
     *             for a stall that is zero or negative - it would read as "no bound".
     */
    StallBoundedInputStream(InputStream aIn, URI aUri, Duration aStall, AlarmScheduler aAlarms)
    {
        super(Objects.requireNonNull(aIn, "aIn"));
        uri = Objects.requireNonNull(aUri, "aUri");
        stall = requirePositive(aStall);
        alarms = Objects.requireNonNull(aAlarms, "aAlarms");
    }


    /**
     * Returns the stall when it is positive.
     *
     * @param aStall
     *            the stall bound.
     * @return {@code aStall}.
     * @throws IllegalArgumentException
     *             for a stall that is zero or negative.
     */
    static Duration requirePositive(Duration aStall)
    {
        Objects.requireNonNull(aStall, "aStall");
        if (aStall.isZero() || aStall.isNegative())
        {
            throw new IllegalArgumentException("a body stall is positive, not " + aStall);
        }
        return aStall;
    }


    @Override
    public int read() throws IOException
    {
        return (int) bounded(super::read);
    }


    @Override
    public int read(byte[] aBuffer, int aOffset, int aLength) throws IOException
    {
        return (int) bounded(() -> super.read(aBuffer, aOffset, aLength));
    }


    @Override
    public long skip(long aCount) throws IOException
    {
        return bounded(() -> super.skip(aCount));
    }


    /**
     * Runs one read under its own alarm. The read's completion and the alarm exclude each other:
     * whichever settles the alarm first decides the read. A read that completed first is a success
     * and its alarm, however late it runs, does nothing; an alarm that fired first closes the
     * stream and the read fails as stalled, even if bytes arrived meanwhile.
     */
    private long bounded(BodyRead aRead) throws IOException
    {
        if (stalled)
        {
            throw stalledException(null);
        }
        ReadAlarm alarm = new ReadAlarm();
        alarm.arm(alarms.schedule(alarm, stall));
        long result = 0;
        IOException failure = null;
        boolean readFirst;
        try
        {
            result = aRead.run();
        }
        catch (IOException ex)
        {
            failure = ex;
        }
        finally
        {
            // also on an unchecked failure, so its alarm can no longer close the stream
            readFirst = alarm.complete();
        }
        if (!readFirst)
        {
            throw stalledException(failure);
        }
        if (failure != null)
        {
            throw failure;
        }
        return result;
    }


    private SocketTimeoutException stalledException(@Nullable IOException aCause)
    {
        SocketTimeoutException why = new SocketTimeoutException("The server sent nothing for "
                + stall.toMillis() + " ms while downloading " + shown(uri));
        if (aCause != null)
        {
            why.initCause(aCause);
        }
        return why;
    }


    /**
     * The URI as a message shows it: its user info dropped so a password never reaches a log or a
     * dialog, as {@code JdkHttpTransport.bodyTimedOut} does. Package-private for tests.
     *
     * @param aUri
     *            the URI.
     * @return {@code aUri} without its user info.
     */
    static URI shown(URI aUri)
    {
        if (aUri.getRawUserInfo() == null)
        {
            return aUri;
        }
        try
        {
            return new URI(aUri.getScheme(), null, aUri.getHost(), aUri.getPort(), aUri.getPath(),
                    aUri.getQuery(), aUri.getFragment());
        }
        catch (URISyntaxException e)
        {
            return URI.create(aUri.getScheme() + "://" + aUri.getHost());
        }
    }


    @SuppressWarnings("PMD.EmptyCatchBlock")
    private void expire()
    {
        stalled = true;
        try
        {
            in.close();
        }
        catch (IOException ex)
        {
            // the read this ends reports the stall; a failing close adds nothing
        }
    }


    private static ScheduledThreadPoolExecutor createWatchdog()
    {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1,
                runnable -> Thread.ofPlatform().daemon().name("cumba-corej-remote body watchdog")
                        .unstarted(runnable));
        // a read that returns in time cancels its alarm: drop it from the queue at once
        executor.setRemoveOnCancelPolicy(true);
        // no thread stays behind while nothing is downloaded
        executor.setKeepAliveTime(10, TimeUnit.SECONDS);
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    /**
     * Schedules the alarm of one read. Package-private so a test can fire an alarm at the exact
     * moment it needs instead of racing a clock.
     */
    @FunctionalInterface
    interface AlarmScheduler
    {

        /**
         * Runs {@code aAlarm} after {@code aDelay} unless the returned future is cancelled first.
         *
         * @param aAlarm
         *            the alarm.
         * @param aDelay
         *            the delay.
         * @return the pending alarm.
         */
        Future<?> schedule(Runnable aAlarm, Duration aDelay);
    }


    /** One read of the body, of any of the three kinds. */
    @FunctionalInterface
    private interface BodyRead
    {

        long run() throws IOException;
    }


    /**
     * The alarm of one read: {@code READING} until the read completes ({@code DONE}) or the alarm
     * fires ({@code STALLED}), whichever wins the compare-and-set.
     */
    private final class ReadAlarm implements Runnable
    {

        private static final int READING = 0;

        private static final int DONE = 1;

        private static final int STALLED = 2;

        private final AtomicInteger state = new AtomicInteger(READING);

        private volatile @Nullable Future<?> scheduled;

        void arm(Future<?> aScheduled)
        {
            scheduled = aScheduled;
        }


        @Override
        public void run()
        {
            if (state.compareAndSet(READING, STALLED))
            {
                expire();
            }
        }


        /**
         * Settles the read as completed.
         *
         * @return {@code false} if the alarm won first.
         */
        boolean complete()
        {
            if (!state.compareAndSet(READING, DONE))
            {
                return false;
            }
            Future<?> pending = scheduled;
            if (pending != null)
            {
                pending.cancel(false);
            }
            return true;
        }
    }
}
