package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * The download body's stall bound (PLAN-bugfix-bounded-product-waits W95): a read that gets nothing
 * within the stall fails naming the URI and the bound, a read that completes first is never cut by
 * its late alarm, and a stall that is no bound is refused.
 */
class StallBoundedInputStreamTest
{

    private static final URI ARTEFACT = URI.create("http://127.0.0.1:1/some/artefact");

    /** A body that sends nothing until it is closed, as a stalled HTTP body does. */
    private static final class SilentBody extends InputStream
    {

        private final CountDownLatch closed = new CountDownLatch(1);

        @Override
        public int read() throws IOException
        {
            return read(new byte[1], 0, 1);
        }


        @Override
        public int read(byte[] aBuffer, int aOffset, int aLength) throws IOException
        {
            try
            {
                closed.await();
            }
            catch (InterruptedException ex)
            {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", ex);
            }
            throw new IOException("the body is closed");
        }


        @Override
        public void close()
        {
            closed.countDown();
        }
    }

    @Test
    void aReadThatGetsNothingFailsWithinTheStallNamingTheUriAndTheBound() throws IOException
    {
        try (InputStream in = new StallBoundedInputStream(new SilentBody(), ARTEFACT,
                Duration.ofMillis(200)))
        {
            SocketTimeoutException why = assertTimeoutPreemptively(Duration.ofSeconds(10),
                    () -> assertThrows(SocketTimeoutException.class, () -> in.read(new byte[8])));
            assertTrue(why.getMessage().contains(ARTEFACT.toString()), why.getMessage());
            assertTrue(why.getMessage().contains("200 ms"), why.getMessage());
            // the stream stays failed: a second read does not block again
            SocketTimeoutException again = assertTimeoutPreemptively(Duration.ofSeconds(1),
                    () -> assertThrows(SocketTimeoutException.class, in::read));
            assertTrue(again.getMessage().contains(ARTEFACT.toString()), again.getMessage());
        }
    }


    @Test
    void anAlarmThatFiresFirstFailsTheReadAndClosesTheBody() throws IOException
    {
        SilentBody body = new SilentBody();
        List<Duration> delays = new ArrayList<>();
        // the alarm fires at once, before the read even starts: the read must fail, not block
        StallBoundedInputStream.AlarmScheduler now = (aAlarm, aDelay) ->
        {
            delays.add(aDelay);
            aAlarm.run();
            return CompletableFuture.completedFuture(null);
        };
        try (InputStream in = new StallBoundedInputStream(body, ARTEFACT, Duration.ofSeconds(60),
                now))
        {
            SocketTimeoutException why = assertTimeoutPreemptively(Duration.ofSeconds(10),
                    () -> assertThrows(SocketTimeoutException.class, () -> in.skip(4)));
            assertEquals(IOException.class, why.getCause().getClass(), "the read's own failure");
            assertEquals(0, body.closed.getCount(), "the body was closed under the read");
            assertEquals(List.of(Duration.ofSeconds(60)), delays);
        }
    }


    @Test
    void aReadThatCompletesFirstIsNeverCutByItsLateAlarm() throws IOException
    {
        List<Runnable> alarms = new ArrayList<>();
        List<Future<?>> pending = new ArrayList<>();
        StallBoundedInputStream.AlarmScheduler held = (aAlarm, aDelay) ->
        {
            alarms.add(aAlarm);
            CompletableFuture<Void> f = new CompletableFuture<>();
            pending.add(f);
            return f;
        };
        byte[] data =
        {
                1, 2, 3, 4, 5
        };
        try (InputStream in = new StallBoundedInputStream(new ByteArrayInputStream(data), ARTEFACT,
                Duration.ofSeconds(1), held))
        {
            assertEquals(1, in.read());
            // the first read's alarm runs late: it must neither fail nor close anything
            alarms.get(0).run();
            byte[] rest = new byte[4];
            assertEquals(4, in.read(rest, 0, 4));
            assertArrayEquals(new byte[]
            {
                    2, 3, 4, 5
            }, rest);
            assertEquals(-1, in.read());
            assertEquals(3, alarms.size(), "one alarm per read");
            assertTrue(pending.stream().allMatch(Future::isCancelled),
                    "every completed read cancels its alarm");
        }
    }


    @Test
    void aStallThatIsNoBoundIsRefused()
    {
        InputStream body = new ByteArrayInputStream(new byte[0]);
        assertThrows(IllegalArgumentException.class,
                () -> new StallBoundedInputStream(body, ARTEFACT, Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new StallBoundedInputStream(body, ARTEFACT, Duration.ofMillis(-1)));
        assertEquals(Duration.ofMillis(1),
                StallBoundedInputStream.requirePositive(Duration.ofMillis(1)));
    }


    /**
     * The message names the bound in milliseconds and the URI without its user info, as
     * {@code JdkHttpTransport.bodyTimedOut} does: a password in a repository URL never reaches a
     * log or a dialog (RV-P27c L6).
     */
    @Test
    void theMessageNamesTheBoundInMillisecondsAndDropsTheUserInfo() throws IOException
    {
        URI secret = URI.create("https://reader:s3cret@repo.example:8443/some/artefact?v=1");
        StallBoundedInputStream.AlarmScheduler now = (aAlarm, aDelay) ->
        {
            aAlarm.run();
            return CompletableFuture.completedFuture(null);
        };
        try (InputStream in = new StallBoundedInputStream(new SilentBody(), secret,
                Duration.ofSeconds(60), now))
        {
            SocketTimeoutException why = assertTimeoutPreemptively(Duration.ofSeconds(10),
                    () -> assertThrows(SocketTimeoutException.class, in::read));
            assertEquals("The server sent nothing for 60000 ms while downloading"
                    + " https://repo.example:8443/some/artefact?v=1", why.getMessage());
            assertFalse(why.getMessage().contains("s3cret"), why.getMessage());
        }
        assertEquals(ARTEFACT, StallBoundedInputStream.shown(ARTEFACT), "no user info: unchanged");
    }
}
