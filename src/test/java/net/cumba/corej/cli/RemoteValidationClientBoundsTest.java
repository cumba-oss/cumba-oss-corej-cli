package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The remote client's bounds (PLAN-bugfix-bounded-product-waits W95): a server that accepts and
 * never answers fails a request within the request timeout, an answer whose body stalls fails
 * within the body stall, the status long poll gets its wait on top, and a large upload over a
 * throttled link is given its time.
 */
class RemoteValidationClientBoundsTest
{

    /** One second each, 512 KiB/s: small enough for a test, the shapes are the production ones. */
    private static final RemoteConfig.Timeouts FAST = new RemoteConfig.Timeouts(
            Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1), 512 * 1024);

    private final CountDownLatch release = new CountDownLatch(1);

    private HttpServer server;

    private volatile HttpHandler handler;

    private final ExecutorService handlers = Executors.newCachedThreadPool();

    @BeforeEach
    // a lambda, not handler::handle: that would read the field now, before a test sets it
    @SuppressWarnings("PMD.LambdaCanBeMethodReference")
    void start() throws IOException
    {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/", exchange -> handler.handle(exchange));
        // a handler that blocks must not hold the next exchange
        server.setExecutor(handlers);
        server.start();
    }


    @AfterEach
    void stop()
    {
        release.countDown();
        server.stop(0);
        handlers.shutdownNow();
    }


    private RemoteValidationClient client()
    {
        return new RemoteValidationClient("http://localhost:" + server.getAddress().getPort(), null,
                FAST);
    }


    private void await()
    {
        try
        {
            release.await(60, TimeUnit.SECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }


    @Test
    void aServerThatAcceptsAndNeverAnswersFailsWithinTheRequestTimeout()
    {
        handler = exchange -> await();
        RemoteValidationClient c = client();
        String base = "http://localhost:" + server.getAddress().getPort();
        long start = System.nanoTime();
        HttpTimeoutException post = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> assertThrows(HttpTimeoutException.class, c::createSession));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(15));
        // RV-P27c L2: the URL, the bound, the property to raise; a POST may still complete
        assertEquals(
                "No answer from POST " + base + "/api/sessions within 1000 ms (raise -D"
                        + RemoteConfig.PROP_REQUEST_TIMEOUT
                        + " to wait longer); the server may still complete this request",
                post.getMessage());
        assertTrue(post.getCause() instanceof HttpTimeoutException, "the JDK's own expiry");
        HttpTimeoutException get = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> assertThrows(HttpTimeoutException.class, c::serverInfo));
        assertEquals("No answer from GET " + base + "/api/info within 1000 ms (raise -D"
                + RemoteConfig.PROP_REQUEST_TIMEOUT + " to wait longer)", get.getMessage());
    }


    /**
     * RV-P27c L2: the upload and the check start are POSTs too, and the long poll names its bound.
     */
    @Test
    void everyPostSaysTheServerMayStillCompleteAndTheLongPollNamesItsBound(@TempDir Path aDir)
        throws IOException
    {
        handler = exchange -> await();
        RemoteValidationClient c = client();
        Path file = Files.write(aDir.resolve("dm.xpt"), new byte[16]);
        HttpTimeoutException upload = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> assertThrows(HttpTimeoutException.class,
                        () -> c.uploadFile("s1", file, "dm.xpt")));
        assertTrue(
                upload.getMessage().contains("POST ") && upload.getMessage()
                        .endsWith("; the server may still complete this request"),
                upload.getMessage());
        assertTrue(upload.getMessage().contains("/api/sessions/s1/files"), upload.getMessage());
        HttpTimeoutException check = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> assertThrows(HttpTimeoutException.class, () -> c.startCheck("s1", Map.of())));
        assertTrue(check.getMessage().endsWith("; the server may still complete this request"),
                check.getMessage());
        HttpTimeoutException poll = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> assertThrows(HttpTimeoutException.class, () -> c.awaitStatus("r1", 1)));
        assertTrue(poll.getMessage().contains("within 2000 ms"), poll.getMessage());
        assertFalse(poll.getMessage().contains("may still complete"), poll.getMessage());
    }


    /** RV-P27c L2: a request's user info never reaches the message. */
    @Test
    void theMessageDropsTheUserInfo()
    {
        HttpRequest r = HttpRequest
                .newBuilder(URI.create("http://u:s3cret@host.example:8080/api/sessions"))
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        String said = RemoteValidationClient.requestTimedOut(r, Duration.ofSeconds(60))
                .getMessage();
        assertTrue(said.startsWith(
                "No answer from POST http://host.example:8080/api/sessions" + " within 60000 ms"),
                said);
        assertFalse(said.contains("s3cret"), said);
    }


    /**
     * CL-P27c LOW-1: when the request's own bound is shorter than the connect bound, it is the one
     * that fires while connecting; the message names it and its property, not the connect bound.
     */
    @Test
    void aConnectExpiryNamesTheShorterBoundAndItsProperty()
    {
        HttpRequest r = HttpRequest
                .newBuilder(URI.create("http://u:s3cret@host.example:8080/api/sessions")).GET()
                .build();
        String requestFired = RemoteValidationClient
                .connectTimedOut(r, Duration.ofSeconds(10), Duration.ofSeconds(3)).getMessage();
        assertEquals(
                "No connection to http://host.example:8080/api/sessions within 3000 ms"
                        + " (raise -D" + RemoteConfig.PROP_REQUEST_TIMEOUT + " to wait longer)",
                requestFired);
        String connectFired = RemoteValidationClient
                .connectTimedOut(r, Duration.ofSeconds(10), Duration.ofSeconds(60)).getMessage();
        assertEquals(
                "No connection to http://host.example:8080/api/sessions within 10000 ms"
                        + " (raise -D" + RemoteConfig.PROP_CONNECT_TIMEOUT + " to wait longer)",
                connectFired);
        String tie = RemoteValidationClient
                .connectTimedOut(r, Duration.ofSeconds(10), Duration.ofSeconds(10)).getMessage();
        assertTrue(tie.contains("within 10000 ms (raise -D" + RemoteConfig.PROP_CONNECT_TIMEOUT),
                tie);
    }


    @Test
    void aReportWhoseBodyStallsFailsWithinTheBodyStallNamingTheUrl()
    {
        handler = exchange ->
        {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody())
            {
                out.write("{\"findings\":[".getBytes(StandardCharsets.UTF_8));
                out.flush();
                await();
            }
        };
        RemoteValidationClient c = client();
        SocketTimeoutException stalled = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> assertThrows(SocketTimeoutException.class, () -> c.fetchReport("run-1")));
        assertTrue(stalled.getMessage().contains("/api/checks/run-1/report"), stalled.getMessage());
        assertTrue(stalled.getMessage().contains("1000 ms"), stalled.getMessage());
    }


    @Test
    void theStatusLongPollGetsItsWaitOnTopOfTheRequestTimeout() throws Exception
    {
        handler = exchange ->
        {
            try
            {
                // longer than the request timeout, shorter than it plus the poll's wait
                Thread.sleep(1500);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"status\":\"RUNNING\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody())
            {
                out.write(body);
            }
        };
        assertEquals("RUNNING", client().awaitStatus("run-1", 2).path("status").asText());
    }


    @Test
    void aLargeUploadOverAThrottledLinkIsNotCut(@TempDir Path dir) throws Exception
    {
        AtomicLong received = new AtomicLong();
        handler = exchange ->
        {
            try (InputStream in = exchange.getRequestBody())
            {
                byte[] buffer = new byte[64 * 1024];
                int n;
                // 64 KiB per 100 ms: about 640 KiB/s, over the accepted 512 KiB/s
                while ((n = in.readNBytes(buffer, 0, buffer.length)) > 0)
                {
                    received.addAndGet(n);
                    Thread.sleep(100);
                }
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(201, -1);
            exchange.close();
        };
        // 1 MiB: the throttled server takes well over the 1 s request timeout to read it
        Path file = Files.write(dir.resolve("big.xpt"), new byte[1024 * 1024]);
        long start = System.nanoTime();
        client().uploadFile("s-1", file, "big.xpt");
        assertTrue(System.nanoTime() - start > TimeUnit.SECONDS.toNanos(1),
                "the upload took longer than the plain request timeout");
        assertTrue(received.get() > 1024 * 1024, "the whole multipart body arrived");
    }


    @Test
    void theBoundsScaleAsDocumented()
    {
        RemoteConfig.Timeouts d = RemoteConfig.Timeouts.DEFAULTS;
        assertEquals(Duration.ofSeconds(10), d.connect());
        assertEquals(Duration.ofSeconds(60), d.request());
        assertEquals(Duration.ofSeconds(60), d.bodyStall());
        assertEquals(Duration.ofSeconds(90), d.longPoll(30));
        assertEquals(Duration.ofSeconds(60 + 16 + 1), d.upload(16L * 64 * 1024));
        assertEquals(Duration.ofSeconds(61), d.upload(0));
        assertThrows(IllegalArgumentException.class,
                () -> new RemoteConfig.Timeouts(Duration.ZERO, d.request(), d.bodyStall(), 1));
        assertThrows(IllegalArgumentException.class,
                () -> new RemoteConfig.Timeouts(d.connect(), d.request(), d.bodyStall(), 0));
    }
}
