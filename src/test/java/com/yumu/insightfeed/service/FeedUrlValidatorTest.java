package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.FetchProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SSRF guard tests, fully offline: DNS is a fake resolver, and IP
 * literals never need resolution at all.
 */
class FeedUrlValidatorTest {

    private static FetchProperties properties(boolean allowPrivate) {
        return new FetchProperties(5_000, 10_000, "test-agent", allowPrivate, 3, 5_242_880);
    }

    /** Fake DNS: known hosts map to canned addresses, others fail. */
    private static FeedUrlValidator validator(boolean allowPrivate,
                                              Map<String, String[]> dns) {
        return new FeedUrlValidator(properties(allowPrivate), host -> {
            String[] ips = dns.get(host);
            if (ips == null) {
                throw new UnknownHostException(host);
            }
            InetAddress[] addresses = new InetAddress[ips.length];
            for (int i = 0; i < ips.length; i++) {
                addresses[i] = InetAddress.getByName(ips[i]);
            }
            return addresses;
        });
    }

    private static FeedUrlValidator validator() {
        return validator(false, Map.of(
                "feeds.example.com", new String[]{"93.184.216.34"},
                "mixed.example.com", new String[]{"93.184.216.34", "10.0.0.5"},
                "internal.example.com", new String[]{"192.168.1.10"},
                "v6.example.com", new String[]{"2606:2800:220:1:248:1893:25c8:1946"}));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://localhost/feed",
            "http://localhost:8080/feed",
            "https://sub.localhost/feed",
            "http://127.0.0.1/feed",
            "http://127.5.0.9/admin",
            "http://10.0.0.5/feed",
            "http://172.16.0.1/feed",
            "http://172.31.255.255/feed",
            "http://192.168.1.1/feed",
            "http://169.254.169.254/latest/meta-data/",
            "http://0.0.0.0/feed",
            "http://[::1]/feed",
            "http://[fe80::1]/feed",
            "http://[fd00::1]/feed",
            "http://[::ffff:127.0.0.1]/feed",
            "http://100.64.0.1/feed"
    })
    void privateAndLoopbackLiteralsAreBlockedAtFetchAndStorage(String url) {
        assertThatThrownBy(() -> validator().validateForFetch(url))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> validator().validateForStorage(url))
                .isInstanceOf(IOException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ftp://feeds.example.com/feed",
            "file:///etc/passwd",
            "gopher://feeds.example.com/feed",
            "https://user:secret@feeds.example.com/feed",
            "https://user@feeds.example.com/feed",
            "https:///feed-without-host",
            "http://0x7f000001/feed",
            "http://2130706433/feed",
            "http://0177.0.0.1/feed",
            "not a url",
            ""
    })
    void badSchemesCredentialsAndHostsAreBlocked(String url) {
        assertThatThrownBy(() -> validator().validateForFetch(url))
                .isInstanceOf(IOException.class)
                .hasMessageNotContaining("secret");
        assertThatThrownBy(() -> validator().validateForStorage(url))
                .isInstanceOf(IOException.class);
    }

    @Test
    void publicHostnameAndLiteralAreAllowed() throws Exception {
        assertThat(validator().validateForFetch("https://feeds.example.com/rss.xml")
                .getHost()).isEqualTo("feeds.example.com");
        assertThat(validator().validateForFetch("https://93.184.216.34/rss.xml")
                .getHost()).isEqualTo("93.184.216.34");
        assertThat(validator().validateForFetch("https://v6.example.com/rss.xml")
                .getHost()).isEqualTo("v6.example.com");
        assertThat(validator().validateForFetch(
                "https://[2606:2800:220:1:248:1893:25c8:1946]/rss.xml")
                .getHost()).contains("2606");
    }

    @Test
    void hostnameResolvingToPrivateAddressIsBlockedAtFetchTime() {
        // Storage-time validation cannot know this without DNS...
        assertThatThrownBy(() -> validator().validateForFetch("https://internal.example.com/feed"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("non-public");
        // ...but one private address among public ones is enough to block.
        assertThatThrownBy(() -> validator().validateForFetch("https://mixed.example.com/feed"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("non-public");
    }

    @Test
    void unresolvableHostnameIsBlockedAtFetchTime() {
        assertThatThrownBy(() -> validator().validateForFetch("https://nope.example.com/feed"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("could not be resolved");
    }

    @Test
    void storageValidationDoesNoDns() throws Exception {
        // Would fail resolution, but storage checks are syntax-only.
        assertThat(validator().validateForStorage("https://nope.example.com/feed")
                .getHost()).isEqualTo("nope.example.com");
    }

    @Test
    void allowPrivateAddressesEscapeHatchForLocalDev() throws Exception {
        FeedUrlValidator local = validator(true, Map.of());
        assertThat(local.validateForFetch("http://localhost:9000/feed").getHost())
                .isEqualTo("localhost");
        assertThat(local.validateForFetch("http://192.168.1.10/feed").getHost())
                .isEqualTo("192.168.1.10");
        // Scheme and credential checks still apply.
        assertThatThrownBy(() -> local.validateForFetch("ftp://localhost/feed"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> local.validateForFetch("http://user:secret@localhost/feed"))
                .isInstanceOf(IOException.class)
                .hasMessageNotContaining("secret");
    }
}
