package net.cumba.corej.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.jspecify.annotations.Nullable;

/**
 * Thin HTTP client for the corej REST validation service, used by {@link CdiscValidate}'s
 * {@code --remote} mode. Wraps the JDK {@link HttpClient}; applies a resolved {@code Authorization}
 * header (basic or bearer) to every request; parses responses with Jackson.
 * <p>
 * Every request is bounded (PLAN-bugfix-bounded-product-waits W95, {@link RemoteConfig.Timeouts}):
 * the connection by the connect timeout; the answer's head by the request timeout - the status long
 * poll's by that plus its {@code waitSeconds}, an upload's by that plus the body's time at the
 * slowest accepted rate; and every read of the answer's body by the body stall. A server that
 * accepts and never answers fails the request with an {@link IOException} instead of holding the
 * CLI for ever; an expired head names the URL, the bound and the property to raise, and for a POST
 * that the server may still complete the request.
 * </p>
 */
final class RemoteValidationClient
{

    private final String baseUrl;

    private final @Nullable String authHeader;

    private final HttpClient http;

    private final ObjectMapper json = new ObjectMapper();

    private final RemoteConfig.Timeouts timeouts;

    RemoteValidationClient(String baseUrl, @Nullable String authHeader)
    {
        this(baseUrl, authHeader, RemoteConfig.Timeouts.DEFAULTS);
    }


    RemoteValidationClient(String baseUrl, @Nullable String authHeader,
            RemoteConfig.Timeouts timeouts)
    {
        this.baseUrl = baseUrl;
        this.authHeader = authHeader;
        this.timeouts = timeouts;
        this.http = HttpClient.newBuilder().connectTimeout(timeouts.connect()).build();
    }

    /** An answer, its body read to the end under the body stall and decoded. */
    private record Answer(int statusCode, String text)
    {
    }


    /**
     * What {@code GET /api/info} says about the server: its HTTP status and, on a 200, the service
     * name, its version and the {@code capabilities} it lists — the check-run request keys it reads
     * ({@code PLAN-feature-remote-collected-date-convention} CDC-D1). A server released before that
     * list existed sends no {@code capabilities} key: {@link #capabilities} is then empty.
     *
     * @param status
     *            the HTTP status of the answer
     * @param readable
     *            {@code true} when the status is 200 and the body is a JSON object whose
     *            {@code capabilities}, when present, is a list
     * @param service
     *            the {@code service} the server names ({@code ""} when it names none)
     * @param version
     *            the {@code version} the server names ({@code ""} when it names none)
     * @param capabilities
     *            the listed capabilities, in the server's order; empty when the list is absent
     * @param detail
     *            on a non-200 answer, the {@code detail} of its problem body, as every other call
     *            names it after the status ({@code ""} when the body carries none, and on a 200)
     */
    record ServerInfo(int status, boolean readable, String service, String version,
            List<String> capabilities, String detail)
    {

        ServerInfo
        {
            capabilities = List.copyOf(capabilities);
        }
    }

    /**
     * Asks {@code GET /api/info} what the server is and which check-run request keys it reads
     * (CDC-D1), through {@link #authed} as every other call: a proxy in front of the server may
     * demand the same credentials. A non-200 answer or an unreadable body is reported in the
     * result, never thrown, so the caller can name it in its refusal.
     *
     * @return the server's answer
     * @throws IOException
     *             on a transport failure
     * @throws InterruptedException
     *             if interrupted while waiting for the response
     */
    ServerInfo serverInfo() throws IOException, InterruptedException
    {
        Answer r = send(authed(HttpRequest.newBuilder(uri("/api/info")))
                .header("Accept", "application/json").GET());
        if (r.statusCode() != 200)
        {
            String detail = extractDetail(body(r));
            return new ServerInfo(r.statusCode(), false, "", "", List.of(),
                    detail != null ? detail : "");
        }
        JsonNode info;
        try
        {
            info = json.readTree(body(r));
        }
        catch (IOException e)
        {
            return new ServerInfo(200, false, "", "", List.of(), "");
        }
        if (info == null || !info.isObject())
        {
            return new ServerInfo(200, false, "", "", List.of(), "");
        }
        String service = info.path("service").asText("");
        String version = info.path("version").asText("");
        JsonNode listed = info.get("capabilities");
        if (listed == null || listed.isNull())
        {
            return new ServerInfo(200, true, service, version, List.of(), "");
        }
        if (!listed.isArray())
        {
            return new ServerInfo(200, false, service, version, List.of(), "");
        }
        List<String> capabilities = new ArrayList<>();
        for (JsonNode c : listed)
        {
            if (c.isTextual())
            {
                capabilities.add(c.asText());
            }
        }
        return new ServerInfo(200, true, service, version, capabilities, "");
    }


    String createSession() throws IOException, InterruptedException
    {
        Answer r = send(authed(HttpRequest.newBuilder(uri("/api/sessions")))
                .header("Accept", "application/json").POST(BodyPublishers.noBody()));
        require(r, 201, "create session");
        return json.readTree(body(r)).path("sessionId").asText();
    }


    void uploadFile(String sessionId, Path file, String filename)
        throws IOException, InterruptedException
    {
        String boundary = "corejBoundary" + UUID.randomUUID();
        byte[] body = multipart(boundary, filename, Files.readAllBytes(file));
        Answer r = send(authed(HttpRequest.newBuilder(uri("/api/sessions/" + sessionId + "/files")))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(BodyPublishers.ofByteArray(body)), timeouts.upload(body.length));
        require(r, 201, "upload " + filename);
    }


    String startCheck(String sessionId, Map<String, Object> request)
        throws IOException, InterruptedException
    {
        String requestJson = json.writeValueAsString(request);
        Answer r = send(
                authed(HttpRequest.newBuilder(uri("/api/sessions/" + sessionId + "/checks")))
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .POST(BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8)));
        require(r, 201, "start check");
        return json.readTree(body(r)).path("checkRunId").asText();
    }


    JsonNode awaitStatus(String runId, int waitSeconds) throws IOException, InterruptedException
    {
        Answer r = send(
                authed(HttpRequest.newBuilder(
                        uri("/api/checks/" + runId + "/status?waitSeconds=" + waitSeconds)))
                                .header("Accept", "application/json").GET(),
                timeouts.longPoll(waitSeconds));
        require(r, 200, "status");
        return json.readTree(body(r));
    }


    String fetchReport(String runId) throws IOException, InterruptedException
    {
        Answer r = send(authed(HttpRequest.newBuilder(uri("/api/checks/" + runId + "/report")))
                .header("Accept", "application/json").GET());
        require(r, 200, "fetch report");
        return body(r);
    }


    /**
     * Fetches the v2 combined-finding report ({@code GET /api/checks/{id}/report-v2}). Mirrors
     * {@link #fetchReport(String)}; the body is the v2 JSON document served verbatim by the server.
     *
     * @param runId
     *            the check run id
     * @return the v2 report JSON
     * @throws IOException
     *             on transport / non-200 response
     * @throws InterruptedException
     *             if interrupted while waiting for the response
     */
    String fetchReportV2(String runId) throws IOException, InterruptedException
    {
        Answer r = send(authed(HttpRequest.newBuilder(uri("/api/checks/" + runId + "/report-v2")))
                .header("Accept", "application/json").GET());
        require(r, 200, "fetch report v2");
        return body(r);
    }


    private HttpRequest.Builder authed(HttpRequest.Builder b)
    {
        return authHeader != null ? b.header("Authorization", authHeader) : b;
    }


    private URI uri(String path)
    {
        return URI.create(baseUrl + path);
    }


    private Answer send(HttpRequest.Builder b) throws IOException, InterruptedException
    {
        return send(b, timeouts.request());
    }


    private Answer send(HttpRequest.Builder b, Duration aTimeout)
        throws IOException, InterruptedException
    {
        // Ask the server to gzip large responses (reports can exceed 70 MiB). The JDK HttpClient
        // does not auto-decompress, so body(...) handles the Content-Encoding: gzip case.
        HttpRequest request = b.header("Accept-Encoding", "gzip").timeout(aTimeout).build();
        // the request timeout ends with the head: the body is read under the stall bound
        HttpResponse<InputStream> r;
        try
        {
            r = http.send(request, BodyHandlers.ofInputStream());
        }
        catch (HttpConnectTimeoutException e)
        {
            throw timedOut(connectTimedOut(request, timeouts.connect(), aTimeout), e);
        }
        catch (HttpTimeoutException e)
        {
            throw timedOut(requestTimedOut(request, aTimeout), e);
        }
        byte[] body;
        try (InputStream in = new StallBoundedInputStream(r.body(), request.uri(),
                timeouts.bodyStall()))
        {
            body = in.readAllBytes();
        }
        return new Answer(r.statusCode(), decode(body, r.headers()));
    }


    /**
     * The expiry of a request's head: names the URL, the bound and the property to raise; for a
     * POST (create session, upload, start check) it also says the server may still complete the
     * request - the client stopped waiting, nothing told the server (the meta repository's
     * {@code .claude/docs/bounded-waits.md}, "Expiry on a call that may still succeed"; RV-P27c
     * L2). Package-private for tests.
     */
    static HttpTimeoutException requestTimedOut(HttpRequest aRequest, Duration aTimeout)
    {
        boolean mayComplete = "POST".equals(aRequest.method());
        return new HttpTimeoutException("No answer from " + aRequest.method() + " "
                + StallBoundedInputStream.shown(aRequest.uri()) + " within " + aTimeout.toMillis()
                + " ms (raise -D" + RemoteConfig.PROP_REQUEST_TIMEOUT + " to wait longer)"
                + (mayComplete ? "; the server may still complete this request" : ""));
    }


    /**
     * The expiry of a request while its connection was still being opened. The JDK reports it as an
     * {@link HttpConnectTimeoutException} whichever bound fired first: the client's connect bound
     * or the request's own bound, when that is the shorter one. The message names the bound that
     * fired - the smaller of the two - and the property that governs it (connect on a tie; CL-P27c
     * LOW-1). Package-private for tests.
     */
    static HttpConnectTimeoutException connectTimedOut(HttpRequest aRequest, Duration aConnect,
            Duration aRequestBound)
    {
        boolean requestFired = aRequestBound.compareTo(aConnect) < 0;
        Duration fired = requestFired ? aRequestBound : aConnect;
        String property = requestFired ? RemoteConfig.PROP_REQUEST_TIMEOUT
                : RemoteConfig.PROP_CONNECT_TIMEOUT;
        return new HttpConnectTimeoutException(
                "No connection to " + StallBoundedInputStream.shown(aRequest.uri()) + " within "
                        + fired.toMillis() + " ms (raise -D" + property + " to wait longer)");
    }


    private static HttpTimeoutException timedOut(HttpTimeoutException aWhy, Throwable aCause)
    {
        aWhy.initCause(aCause);
        return aWhy;
    }


    private static String body(Answer r)
    {
        return r.text();
    }


    /**
     * Decodes a response body to a UTF-8 string, transparently gunzipping it when the server
     * answered with {@code Content-Encoding: gzip}.
     */
    private static String decode(byte[] raw, HttpHeaders headers) throws IOException
    {
        if (raw.length == 0)
        {
            return "";
        }
        String encoding = headers.firstValue("Content-Encoding").orElse("");
        if ("gzip".equalsIgnoreCase(encoding))
        {
            try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(raw)))
            {
                return new String(gz.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        return new String(raw, StandardCharsets.UTF_8);
    }


    private void require(Answer r, int expected, String what) throws IOException
    {
        if (r.statusCode() != expected)
        {
            String detail = extractDetail(body(r));
            throw new IOException("Remote " + what + " failed: HTTP " + r.statusCode()
                    + (detail != null ? " - " + detail : ""));
        }
    }


    private @Nullable String extractDetail(String body)
    {
        if (body == null || body.isBlank())
        {
            return null;
        }
        try
        {
            JsonNode detail = json.readTree(body).get("detail");
            return detail != null && !detail.isNull() ? detail.asText() : null;
        }
        catch (IOException e)
        {
            return null;
        }
    }


    private static byte[] multipart(String boundary, String filename, byte[] content)
        throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String head = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"filename\"\r\n\r\n" + filename + "\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(content);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }
}
