package net.cumba.corej.cli;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import org.jspecify.annotations.Nullable;

/**
 * Resolves the {@code --remote} target and its authentication for {@link CdiscValidate}.
 *
 * <p>
 * Each value is taken from the command-line option when present, otherwise from a system property
 * (precedence: <b>CLI option &gt; system property</b>). A later change will load those system
 * properties from a fixed properties file (user home, falling back to the install dir) so a user
 * can pin local/remote mode without passing flags — this resolver already reads {@link System
 * #getProperty}, so that feature only needs to populate the properties.
 * </p>
 *
 * <p>
 * Mode is <em>remote</em> iff a base URL resolves. Authentication is bearer-token when a token
 * resolves, else HTTP Basic when a user resolves (token wins if both are set), else none.
 * </p>
 *
 * <p>
 * Every request to the server is bounded ({@link Timeouts}, PLAN-bugfix-bounded-product-waits W95):
 * the bounds come from the system properties {@value #PROP_CONNECT_TIMEOUT},
 * {@value #PROP_REQUEST_TIMEOUT} and {@value #PROP_BODY_STALL} (whole seconds, positive), else
 * their defaults; a value that is not a positive whole number is refused. They are read only in
 * remote mode: a local run ignores them.
 * </p>
 */
final class RemoteConfig
{

    static final String PROP_URL = "corej.remote.url";

    static final String PROP_USER = "corej.remote.user";

    static final String PROP_PASSWORD = "corej.remote.password";

    static final String PROP_TOKEN = "corej.remote.token";

    static final String PROP_CONNECT_TIMEOUT = "corej.remote.connectTimeoutSeconds";

    static final String PROP_REQUEST_TIMEOUT = "corej.remote.requestTimeoutSeconds";

    static final String PROP_BODY_STALL = "corej.remote.bodyStallSeconds";

    /**
     * The bounds of the remote client's requests.
     *
     * @param connect
     *            how long opening a connection may take.
     * @param request
     *            how long a request may wait for the answer's head; the status long poll gets its
     *            {@code waitSeconds} on top, an upload its body size at {@code minUploadRate}.
     * @param bodyStall
     *            how long one read of an answer's body may get nothing (a report is large: the
     *            bound is per read, so a body that keeps moving is never cut).
     * @param minUploadRate
     *            the slowest upload, in bytes per second, that is still given its time.
     */
    record Timeouts(Duration connect, Duration request, Duration bodyStall, long minUploadRate)
    {

        /** The defaults: 10 s connect, 60 s request, 60 s body stall, 64 KiB/s upload. */
        static final Timeouts DEFAULTS = new Timeouts(Duration.ofSeconds(10),
                Duration.ofSeconds(60), Duration.ofSeconds(60), 64 * 1024);

        Timeouts
        {
            requirePositive(connect, "connect");
            requirePositive(request, "request");
            requirePositive(bodyStall, "bodyStall");
            if (minUploadRate <= 0)
            {
                throw new IllegalArgumentException(
                        "the upload rate is positive, not " + minUploadRate);
            }
        }


        /** The status long poll's bound: the request's plus the server's wait. */
        Duration longPoll(int aWaitSeconds)
        {
            return request.plusSeconds(Math.max(0, aWaitSeconds));
        }


        /** An upload's bound: the request's plus the body's time at the slowest rate. */
        Duration upload(long aBytes)
        {
            return request.plusSeconds(Math.max(0, aBytes) / minUploadRate + 1);
        }


        private static void requirePositive(Duration aBound, String aName)
        {
            java.util.Objects.requireNonNull(aBound, aName);
            if (aBound.isZero() || aBound.isNegative())
            {
                throw new IllegalArgumentException(
                        "the " + aName + " bound is positive, not " + aBound);
            }
        }
    }

    private final @Nullable String baseUrl;

    private final @Nullable String authHeader;

    private final Timeouts timeouts;

    private RemoteConfig(@Nullable String baseUrl, @Nullable String authHeader, Timeouts timeouts)
    {
        this.baseUrl = baseUrl;
        this.authHeader = authHeader;
        this.timeouts = timeouts;
    }


    /**
     * Resolves the configuration.
     *
     * @param args
     *            the parsed command line.
     * @return the configuration.
     * @throws IllegalArgumentException
     *             when a timeout property is not a positive whole number of seconds - read only
     *             when a URL resolves (a local run never uses them).
     */
    static RemoteConfig resolve(CdiscValidate.Args args)
    {
        String url = firstNonBlank(args.remote, System.getProperty(PROP_URL));
        String token = firstNonBlank(args.remoteToken, System.getProperty(PROP_TOKEN));
        String user = firstNonBlank(args.remoteUser, System.getProperty(PROP_USER));
        String password = firstNonBlank(args.remotePassword, System.getProperty(PROP_PASSWORD));

        String auth = null;
        if (token != null)
        {
            auth = "Bearer " + token;
        }
        else if (user != null)
        {
            String raw = user + ":" + (password != null ? password : "");
            auth = "Basic "
                    + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }
        Timeouts d = Timeouts.DEFAULTS;
        // the bounds are read only for a remote run: a bad remote-only property must not break a
        // local run that never uses it (RV-P27c L1); remote means what isRemote() tests, a URL
        // that survives normalise - a URL of slashes only is a local run (CL-P27c NIT-1)
        String baseUrl = normalise(url);
        Timeouts timeouts = baseUrl == null ? d
                : new Timeouts(seconds(PROP_CONNECT_TIMEOUT, d.connect()),
                        seconds(PROP_REQUEST_TIMEOUT, d.request()),
                        seconds(PROP_BODY_STALL, d.bodyStall()), d.minUploadRate());
        return new RemoteConfig(baseUrl, auth, timeouts);
    }


    /** The bounds of the remote client's requests. */
    Timeouts timeouts()
    {
        return timeouts;
    }


    private static Duration seconds(String aProperty, Duration aDefault)
    {
        String raw = System.getProperty(aProperty);
        if (raw == null || raw.isBlank())
        {
            return aDefault;
        }
        long value;
        try
        {
            value = Long.parseLong(raw.strip());
        }
        catch (NumberFormatException e)
        {
            throw new IllegalArgumentException(
                    aProperty + " is a whole number of seconds, not '" + raw + "'", e);
        }
        if (value <= 0)
        {
            throw new IllegalArgumentException(aProperty + " is positive, not " + value);
        }
        return Duration.ofSeconds(value);
    }


    boolean isRemote()
    {
        return baseUrl != null;
    }


    /** Base URL with any trailing slash removed; {@code null} when no URL resolved. */
    @Nullable
    String baseUrl()
    {
        return baseUrl;
    }


    /** The {@code Authorization} header value, or {@code null} for unauthenticated. */
    @Nullable
    String authHeader()
    {
        return authHeader;
    }


    private static @Nullable String normalise(@Nullable String url)
    {
        if (url == null)
        {
            return null;
        }
        String trimmed = url.strip();
        while (trimmed.endsWith("/"))
        {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.isEmpty() ? null : trimmed;
    }


    private static @Nullable String firstNonBlank(@Nullable String a, @Nullable String b)
    {
        if (a != null && !a.isBlank())
        {
            return a;
        }
        if (b != null && !b.isBlank())
        {
            return b;
        }
        return null;
    }
}
