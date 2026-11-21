package net.cumba.corej.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link RemoteConfig} URL/auth resolution and CLI-over-system-property precedence.
 */
class RemoteConfigTest
{

    @BeforeEach
    @AfterEach
    void clearProps()
    {
        System.clearProperty(RemoteConfig.PROP_URL);
        System.clearProperty(RemoteConfig.PROP_USER);
        System.clearProperty(RemoteConfig.PROP_PASSWORD);
        System.clearProperty(RemoteConfig.PROP_TOKEN);
        System.clearProperty(RemoteConfig.PROP_CONNECT_TIMEOUT);
        System.clearProperty(RemoteConfig.PROP_REQUEST_TIMEOUT);
        System.clearProperty(RemoteConfig.PROP_BODY_STALL);
    }


    private static CdiscValidate.Args args()
    {
        return new CdiscValidate.Args();
    }


    @Test
    void notRemoteWhenNoUrlAnywhere()
    {
        assertFalse(RemoteConfig.resolve(args()).isRemote());
    }


    @Test
    void cliUrlOverridesSystemProperty()
    {
        System.setProperty(RemoteConfig.PROP_URL, "http://sys:8080");
        CdiscValidate.Args a = args();
        a.remote = "http://cli:9090";
        RemoteConfig c = RemoteConfig.resolve(a);
        assertTrue(c.isRemote());
        assertEquals("http://cli:9090", c.baseUrl());
    }


    @Test
    void systemPropertyUrlUsedWhenNoCliOption()
    {
        System.setProperty(RemoteConfig.PROP_URL, "http://sys:8080/");
        RemoteConfig c = RemoteConfig.resolve(args());
        assertTrue(c.isRemote());
        assertEquals("http://sys:8080", c.baseUrl()); // trailing slash stripped
    }


    @Test
    void basicAuthHeaderFromCliOptions()
    {
        CdiscValidate.Args a = args();
        a.remote = "http://h";
        a.remoteUser = "alice";
        a.remotePassword = "secret";
        String expected = "Basic " + Base64.getEncoder()
                .encodeToString("alice:secret".getBytes(StandardCharsets.UTF_8));
        assertEquals(expected, RemoteConfig.resolve(a).authHeader());
    }


    @Test
    void basicAuthHeaderFromSystemProperties()
    {
        System.setProperty(RemoteConfig.PROP_URL, "http://h");
        System.setProperty(RemoteConfig.PROP_USER, "bob");
        System.setProperty(RemoteConfig.PROP_PASSWORD, "pw");
        String expected = "Basic "
                + Base64.getEncoder().encodeToString("bob:pw".getBytes(StandardCharsets.UTF_8));
        assertEquals(expected, RemoteConfig.resolve(args()).authHeader());
    }


    @Test
    void bearerTokenHeader()
    {
        CdiscValidate.Args a = args();
        a.remote = "http://h";
        a.remoteToken = "tok123";
        assertEquals("Bearer tok123", RemoteConfig.resolve(a).authHeader());
    }


    @Test
    void tokenWinsOverBasic()
    {
        CdiscValidate.Args a = args();
        a.remote = "http://h";
        a.remoteUser = "alice";
        a.remotePassword = "secret";
        a.remoteToken = "tok";
        assertEquals("Bearer tok", RemoteConfig.resolve(a).authHeader());
    }


    @Test
    void noAuthHeaderWhenUnconfigured()
    {
        CdiscValidate.Args a = args();
        a.remote = "http://h";
        assertNull(RemoteConfig.resolve(a).authHeader());
    }


    @Test
    void theTimeoutsDefaultWithoutProperties()
    {
        assertEquals(RemoteConfig.Timeouts.DEFAULTS, RemoteConfig.resolve(args()).timeouts());
    }


    @Test
    void theTimeoutsComeFromTheirProperties()
    {
        System.setProperty(RemoteConfig.PROP_CONNECT_TIMEOUT, "5");
        System.setProperty(RemoteConfig.PROP_REQUEST_TIMEOUT, " 120 ");
        System.setProperty(RemoteConfig.PROP_BODY_STALL, "300");
        RemoteConfig.Timeouts t = RemoteConfig.resolve(args()).timeouts();
        assertEquals(Duration.ofSeconds(5), t.connect());
        assertEquals(Duration.ofMinutes(2), t.request());
        assertEquals(Duration.ofMinutes(5), t.bodyStall());
        assertEquals(RemoteConfig.Timeouts.DEFAULTS.minUploadRate(), t.minUploadRate());
    }


    @Test
    void aTimeoutThatIsNoPositiveWholeNumberIsRefused()
    {
        System.setProperty(RemoteConfig.PROP_REQUEST_TIMEOUT, "0");
        IllegalArgumentException zero = assertThrows(IllegalArgumentException.class,
                () -> RemoteConfig.resolve(args()));
        assertTrue(zero.getMessage().contains(RemoteConfig.PROP_REQUEST_TIMEOUT),
                zero.getMessage());
        System.setProperty(RemoteConfig.PROP_REQUEST_TIMEOUT, "1m");
        IllegalArgumentException word = assertThrows(IllegalArgumentException.class,
                () -> RemoteConfig.resolve(args()));
        assertTrue(word.getMessage().contains("'1m'"), word.getMessage());
    }
}
