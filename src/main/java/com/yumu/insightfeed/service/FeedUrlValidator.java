package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.FetchProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * SSRF guard for user-supplied feed URLs.
 *
 * <p>Two levels of checking:
 * <ul>
 *   <li>{@link #validateForStorage} — no DNS. Scheme must be http/https,
 *       no embedded credentials, a real host must be present, and
 *       literal loopback/private/link-local addresses (plus
 *       {@code localhost}) are rejected. Used when a source is created
 *       or updated, so the API fails fast without a DNS lookup.</li>
 *   <li>{@link #validateForFetch} — everything above, plus the hostname
 *       is resolved and <em>every</em> resolved address must be a public
 *       unicast address. Used immediately before each download and
 *       again for every redirect target, because DNS answers (and
 *       redirect targets) can change after a source is stored.</li>
 * </ul>
 *
 * <p>Known limitation: this is a check-then-connect guard. Java's
 * {@code HttpClient} resolves the hostname again when connecting, so a
 * hostile DNS server could in theory answer public during validation
 * and private during connect (DNS-rebinding TOCTOU). Fully closing
 * that requires connecting to the validated address while preserving
 * Host/SNI, which {@code HttpClient} does not expose; it is out of
 * scope here and noted in the README.
 *
 * <p>{@code insightfeed.fetch.allow-private-addresses=true} skips the
 * address checks (scheme/credential/host checks still apply) for local
 * development against a local feed. It must stay off in production.
 *
 * <p>Error messages never echo the URL, so a rejected URL containing
 * credentials cannot leak them into logs or API responses.
 */
@Component
public class FeedUrlValidator {

    /** DNS resolution seam so tests never touch real DNS. */
    @FunctionalInterface
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final FetchProperties properties;
    private final HostResolver resolver;

    @Autowired
    public FeedUrlValidator(FetchProperties properties) {
        this(properties, InetAddress::getAllByName);
    }

    /** Package-private so tests can inject a fake resolver. */
    FeedUrlValidator(FetchProperties properties, HostResolver resolver) {
        this.properties = properties;
        this.resolver = resolver;
    }

    /** Syntax + literal-address checks only; performs no DNS lookup. */
    public URI validateForStorage(String url) throws IOException {
        URI uri = parseAndCheckSyntax(url);
        checkLiteralAddress(uri.getHost());
        return uri;
    }

    /** Full checks including DNS resolution of the hostname. */
    public URI validateForFetch(String url) throws IOException {
        return validateForFetch(parseAndCheckSyntax(url));
    }

    /** Full checks for an already-parsed URI (e.g. a redirect target). */
    public URI validateForFetch(URI uri) throws IOException {
        checkSyntax(uri);
        String host = uri.getHost();
        if (checkLiteralAddress(host)) {
            return uri; // IP literal: already fully checked, no DNS needed.
        }
        if (properties.allowPrivateAddresses()) {
            return uri;
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException e) {
            throw new IOException("Feed host could not be resolved: " + host, e);
        }
        if (addresses == null || addresses.length == 0) {
            throw new IOException("Feed host could not be resolved: " + host);
        }
        for (InetAddress address : addresses) {
            if (!isPublicAddress(address)) {
                throw new IOException(
                        "Feed host resolves to a non-public address: " + host);
            }
        }
        return uri;
    }

    private URI parseAndCheckSyntax(String url) throws IOException {
        if (url == null || url.isBlank()
                || url.chars().anyMatch(c -> c <= ' ' || c == 0x7f)) {
            throw new IOException("Feed URL is missing or contains whitespace/control characters");
        }
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException e) {
            throw new IOException("Feed URL is not a valid URI", e);
        }
        checkSyntax(uri);
        return uri;
    }

    private void checkSyntax(URI uri) throws IOException {
        String scheme = uri.getScheme() == null
                ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IOException("Feed URL scheme must be http or https");
        }
        if (uri.getUserInfo() != null) {
            throw new IOException("Feed URL must not contain credentials");
        }
        // getHost() is null for registry-based authorities (e.g. hosts
        // with underscores); numeric odd forms are rejected below.
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IOException("Feed URL must contain a valid host");
        }
        int port = uri.getPort();
        if (port == 0 || port > 65_535) {
            throw new IOException("Feed URL port is out of range");
        }
        String normalizedHost = normalizeHost(host);
        if (!properties.allowPrivateAddresses()
                && (normalizedHost.equals("localhost")
                || normalizedHost.endsWith(".localhost"))) {
            throw new IOException("Feed URL host must not be localhost");
        }
        // Reject non-canonical numeric hosts (e.g. 2130706433, 0177.0.0.1)
        // that some resolvers would interpret as IP addresses.
        if (isNumericHost(normalizedHost) && parseIpv4Literal(normalizedHost) == null) {
            throw new IOException("Feed URL host is not a valid address");
        }
    }

    /**
     * Checks IP-literal hosts (and localhost names) without DNS.
     *
     * @return true if the host was an IP literal (fully checked here)
     */
    private boolean checkLiteralAddress(String host) throws IOException {
        String normalizedHost = normalizeHost(host);
        byte[] ipv4 = parseIpv4Literal(normalizedHost);
        if (ipv4 != null) {
            if (!properties.allowPrivateAddresses() && !isPublicIpv4(ipv4)) {
                throw new IOException("Feed URL host is a non-public address");
            }
            return true;
        }
        if (normalizedHost.contains(":")) {
            // IPv6 literal; getByName parses literals without DNS.
            InetAddress address;
            try {
                address = InetAddress.getByName(normalizedHost);
            } catch (UnknownHostException e) {
                throw new IOException("Feed URL host is not a valid address", e);
            }
            if (!properties.allowPrivateAddresses() && !isPublicAddress(address)) {
                throw new IOException("Feed URL host is a non-public address");
            }
            return true;
        }
        return false;
    }

    private static String normalizeHost(String host) {
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * True for hosts made only of numeric labels — decimal
     * ({@code 2130706433}, {@code 0177.0.0.1}) or hex
     * ({@code 0x7f000001}, {@code 0x7f.0.0.1}) — which some resolvers
     * interpret as IP addresses. Only canonical dotted-quad IPv4
     * literals are allowed through (checked by the caller).
     */
    private static boolean isNumericHost(String host) {
        for (String label : host.split("\\.", -1)) {
            if (!label.matches("(?i)0x[0-9a-f]+|[0-9]+")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Parses a canonical dotted-quad IPv4 literal, or returns null if the
     * host is not one. Leading zeros are rejected (octal ambiguity).
     */
    static byte[] parseIpv4Literal(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3
                    || (part.length() > 1 && part.charAt(0) == '0')
                    || !part.chars().allMatch(Character::isDigit)) {
                return null;
            }
            int value = Integer.parseInt(part);
            if (value > 255) {
                return null;
            }
            bytes[i] = (byte) value;
        }
        return bytes;
    }

    /** True only for globally routable unicast addresses. */
    static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return isPublicIpv4(bytes);
        }
        if (bytes.length == 16) {
            // IPv4-mapped IPv6 (::ffff:a.b.c.d): judge the embedded IPv4.
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                mapped &= bytes[i] == 0;
            }
            mapped &= bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff;
            if (mapped) {
                return isPublicIpv4(new byte[]{bytes[12], bytes[13], bytes[14], bytes[15]});
            }
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            if ((first & 0xfe) == 0xfc) {
                return false; // fc00::/7 unique-local
            }
            if (first == 0xfe && (second & 0xc0) == 0x80) {
                return false; // fe80::/10 link-local
            }
            if (first == 0x20 && second == 0x01
                    && bytes[2] == 0x0d && bytes[3] == (byte) 0xb8) {
                return false; // 2001:db8::/32 documentation
            }
            return true;
        }
        return false;
    }

    /** True only for globally routable IPv4 unicast addresses. */
    static boolean isPublicIpv4(byte[] b) {
        int a = b[0] & 0xff;
        int c = b[1] & 0xff;
        int d = b[2] & 0xff;
        if (a == 0 || a == 10 || a == 127) {
            return false; // "this host", private, loopback
        }
        if (a == 100 && (c & 0xc0) == 0x40) {
            return false; // 100.64.0.0/10 CGNAT shared address space
        }
        if (a == 169 && c == 254) {
            return false; // link-local, incl. cloud metadata 169.254.169.254
        }
        if (a == 172 && (c & 0xf0) == 0x10) {
            return false; // 172.16.0.0/12 private
        }
        if (a == 192 && c == 0 && d == 0) {
            return false; // 192.0.0.0/24 IETF special registry
        }
        if (a == 192 && c == 0 && d == 2) {
            return false; // 192.0.2.0/24 TEST-NET-1
        }
        if (a == 192 && c == 168) {
            return false; // private
        }
        if (a == 198 && (c & 0xfe) == 0x12) {
            return false; // 198.18.0.0/15 benchmarking
        }
        if (a == 198 && c == 51 && d == 100) {
            return false; // 198.51.100.0/24 TEST-NET-2
        }
        if (a == 203 && c == 0 && d == 113) {
            return false; // 203.0.113.0/24 TEST-NET-3
        }
        if (a >= 224) {
            return false; // multicast (224/4) and reserved (240/4, broadcast)
        }
        return true;
    }
}
