package org.veltismc.security.resourceguard.intake;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.VRGConstants;

/**
 * Downloads a pack over a pinned address. DNS is resolved once for validation,
 * then the socket connects to the validated address with the original Host/SNI.
 * Redirects are revalidated individually and Content-Length is advisory only.
 */
public record UrlDownloadIntake(String url, ResourcePackSource source, String sourceId)
        implements ResourcePackIntake {

    private static final int MAX_REDIRECTS = 3;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 15_000;
    private static final int MAX_HEADER_BYTES = 64 * 1024;
    private static final int MAX_HEADERS = 100;
    private static final int MAX_LINE_BYTES = 8192;

    @Override
    public StagedContent stage(VRGConfig config, Path stagingRoot) throws IOException {
        URI current = validate(url, config);
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            ValidatedTarget target = resolve(current, config);
            PinnedResponse response = null;
            IOException lastFailure = null;
            for (InetAddress address : target.addresses()) {
                try {
                    response = request(target, address, config);
                    break;
                } catch (IOException e) {
                    lastFailure = e;
                }
            }
            if (response == null) {
                throw lastFailure == null
                        ? new IOException("resource pack host could not be contacted")
                        : new IOException("resource pack download failed: " + lastFailure.getMessage(), lastFailure);
            }
            try (PinnedResponse active = response) {
                int status = active.status();
                if (status >= 300 && status < 400) {
                    String location = active.header("Location");
                    if (location == null || location.isBlank()) {
                        throw new IOException("redirect without Location header");
                    }
                    current = validate(current.resolve(location).toString(), config);
                    continue;
                }
                if (status < 200 || status >= 300) {
                    throw new IOException("resource pack download failed with HTTP " + status);
                }
                String declared = active.header("Content-Length");
                if (declared != null) {
                    try {
                        long length = Long.parseLong(declared.trim());
                        if (length > config.limits().maxPackBytes()) {
                            throw new IOException("declared Content-Length exceeds the configured limit");
                        }
                    } catch (NumberFormatException e) {
                        throw new IOException("declared Content-Length is invalid");
                    }
                }
                byte[] bytes = active.chunked()
                        ? readChunked(active.body(), config.limits().maxPackBytes())
                        : Digests.readBounded(active.body(), config.limits().maxPackBytes());
                return StagedContent.stage(bytes, stagingRoot, source, sourceId,
                        VRGConstants.SCANNER_VERSION, config.limits().maxPackBytes());
            }
        }
        throw new IOException("too many redirects while downloading a resource pack");
    }

    private static PinnedResponse request(ValidatedTarget target, InetAddress address,
                                          VRGConfig config) throws IOException {
        URI uri = target.uri();
        boolean secure = uri.getScheme().equalsIgnoreCase("https");
        int port = uri.getPort() != -1 ? uri.getPort() : (secure ? 443 : 80);
        Socket socket;
        if (secure) {
            SSLSocket ssl = (SSLSocket) SSLSocketFactory.getDefault().createSocket();
            SSLParameters parameters = ssl.getSSLParameters();
            parameters.setServerNames(List.of(new SNIHostName(uri.getHost())));
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            ssl.setSSLParameters(parameters);
            socket = ssl;
        } else {
            socket = new Socket();
        }
        socket.setSoTimeout(READ_TIMEOUT_MS);
        try {
            socket.connect(new InetSocketAddress(address, port), CONNECT_TIMEOUT_MS);
            if (socket instanceof SSLSocket ssl) ssl.startHandshake();
            OutputStream out = socket.getOutputStream();
            String requestPath = uri.getRawPath() == null || uri.getRawPath().isEmpty()
                    ? "/" : uri.getRawPath();
            if (uri.getRawQuery() != null) requestPath += "?" + uri.getRawQuery();
            String host = uri.getHost() + (uri.getPort() != -1 ? ":" + uri.getPort() : "");
            String request = "GET " + requestPath + " HTTP/1.1\r\n"
                    + "Host: " + host + "\r\n"
                    + "Accept-Encoding: identity\r\n"
                    + "User-Agent: VeltisResourceGuard/" + VRGConstants.SCANNER_VERSION + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            InputStream in = socket.getInputStream();
            int status;
            Map<String, String> headers;
            while (true) {
                String statusLine = readLine(in);
                String[] parts = statusLine.split(" ", 3);
                if (parts.length < 2) throw new IOException("malformed HTTP status line");
                try {
                    status = Integer.parseInt(parts[1]);
                } catch (NumberFormatException e) {
                    throw new IOException("malformed HTTP status code");
                }
                headers = readHeaders(in);
                if (status != 100) break;
            }
            boolean chunked = headers.getOrDefault("transfer-encoding", "")
                    .toLowerCase(Locale.ROOT).contains("chunked");
            return new PinnedResponse(socket, in, status, headers, chunked);
        } catch (IOException | RuntimeException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // The original failure is the useful one.
            }
            throw e instanceof IOException io ? io : new IOException("pinned connection failed", e);
        }
    }

    private static Map<String, String> readHeaders(InputStream in) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        int count = 0;
        int bytes = 0;
        while (true) {
            String line = readLine(in);
            bytes += line.length() + 2;
            if (bytes > MAX_HEADER_BYTES || ++count > MAX_HEADERS) {
                throw new IOException("HTTP response headers exceed the configured bound");
            }
            if (line.isEmpty()) return headers;
            int colon = line.indexOf(':');
            if (colon <= 0) throw new IOException("malformed HTTP response header");
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            headers.put(name, value);
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        while (true) {
            int value = in.read();
            if (value < 0) throw new IOException("HTTP response ended before a complete line");
            if (value == '\n') break;
            if (line.size() >= MAX_LINE_BYTES) throw new IOException("HTTP response line is too long");
            line.write(value);
        }
        byte[] raw = line.toByteArray();
        int length = raw.length;
        if (length > 0 && raw[length - 1] == '\r') length--;
        return new String(raw, 0, length, StandardCharsets.ISO_8859_1);
    }

    private static byte[] readChunked(InputStream in, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long total = 0;
        while (true) {
            String sizeLine = readLine(in);
            int separator = sizeLine.indexOf(';');
            String token = (separator < 0 ? sizeLine : sizeLine.substring(0, separator)).trim();
            long size;
            try {
                size = Long.parseLong(token, 16);
            } catch (NumberFormatException e) {
                throw new IOException("malformed HTTP chunk size");
            }
            if (size < 0 || total + size > limit) {
                throw new IOException("chunked response exceeds the configured size limit");
            }
            if (size == 0) {
                int trailerBytes = 0;
                while (!readLine(in).isEmpty()) {
                    trailerBytes += MAX_LINE_BYTES;
                    if (trailerBytes > MAX_HEADER_BYTES) {
                        throw new IOException("HTTP trailers exceed the configured bound");
                    }
                }
                break;
            }
            byte[] buffer = new byte[8192];
            long remaining = size;
            while (remaining > 0) {
                int chunk = (int) Math.min(buffer.length, remaining);
                int read = in.read(buffer, 0, chunk);
                if (read < 0) throw new IOException("truncated HTTP chunk");
                out.write(buffer, 0, read);
                remaining -= read;
                total += read;
            }
            if (!readLine(in).isEmpty()) throw new IOException("malformed HTTP chunk terminator");
        }
        return out.toByteArray();
    }

    /** Rejects non-HTTP schemes, userinfo, private destinations and malformed hosts. */
    public static URI validate(String rawUrl, VRGConfig config) throws IOException {
        return resolve(parse(rawUrl), config).uri();
    }

    /** Used by tests and operators to check a URL without downloading it. */
    public static URI validateForTests(String url, VRGConfig config) throws IOException {
        return validate(url, config);
    }

    private static URI parse(String rawUrl) throws IOException {
        if (rawUrl == null || rawUrl.length() > 2048) {
            throw new IOException("resource pack URL is missing or too long");
        }
        URI uri;
        try {
            uri = new URI(rawUrl.trim());
        } catch (URISyntaxException e) {
            throw new IOException("malformed resource pack URL", e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IOException("unsupported resource pack URL scheme: " + scheme);
        }
        if (uri.getRawUserInfo() != null || uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IOException("resource pack URL must not contain userinfo and must name a host");
        }
        if (uri.getPort() != -1 && (uri.getPort() < 1 || uri.getPort() > 65535)) {
            throw new IOException("resource pack URL has an invalid port");
        }
        return uri;
    }

    private static ValidatedTarget resolve(URI uri, VRGConfig config) throws IOException {
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(uri.getHost());
        } catch (IOException e) {
            throw new IOException("cannot resolve resource pack host", e);
        }
        if (addresses.length == 0) {
            throw new IOException("resource pack host has no addresses");
        }
        List<InetAddress> allowed = new ArrayList<>();
        for (InetAddress address : addresses) {
            if (!config.allowPrivateNetworkUrls() && !isPublic(address)) {
                throw new IOException("resource pack URL resolves to a restricted destination");
            }
            allowed.add(address);
        }
        return new ValidatedTarget(uri, List.copyOf(allowed));
    }

    private static boolean isPublic(InetAddress address) {
        if (address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isAnyLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] raw = address.getAddress();
        if (isIpv4Mapped(raw)) {
            return isPublicIpv4(raw[12] & 0xFF, raw[13] & 0xFF, raw[14] & 0xFF, raw[15] & 0xFF);
        }
        if (raw.length == 4) {
            return isPublicIpv4(raw[0] & 0xFF, raw[1] & 0xFF, raw[2] & 0xFF, raw[3] & 0xFF);
        }
        if (raw.length == 16) return isPublicIpv6(raw);
        return false;
    }

    private static boolean isIpv4Mapped(byte[] raw) {
        if (raw.length != 16) return false;
        for (int i = 0; i < 10; i++) {
            if (raw[i] != 0) return false;
        }
        return raw[10] == 0xFF && raw[11] == 0xFF;
    }

    private static boolean isPublicIpv4(int a, int b, int c, int d) {
        if (a == 0 || a == 10 || a == 127 || a >= 224) return false;
        if (a == 100 && b >= 64 && b <= 127) return false;
        if (a == 169 && b == 254) return false;
        if (a == 172 && b >= 16 && b <= 31) return false;
        if (a == 192 && (b == 0 || b == 168)) return false;
        if (a == 198 && ((b == 18) || (b == 19) || (b == 51 && c == 100))) return false;
        return !(a == 203 && b == 0 && c == 113);
    }

    private static boolean isPublicIpv6(byte[] raw) {
        if ((raw[0] & 0xFE) == 0xFC) return false; // fc00::/7 unique local
        if (raw[0] == 0xFE && (raw[1] & 0xC0) == 0x80) return false; // fe80::/10 link local
        if (raw[0] == 0xFE && (raw[1] & 0xC0) == 0xC0) return false; // fec0::/10 site local
        if (raw[0] == 0x20 && raw[1] == 0x01 && raw[2] == 0x0D && raw[3] == 0xB8) return false;
        if (raw[0] == 0x01 && raw[1] == 0x00) {
            boolean discardOnly = true;
            for (int i = 2; i < 8; i++) {
                if (raw[i] != 0) discardOnly = false;
            }
            if (discardOnly) return false;
        }
        return true;
    }

    private record ValidatedTarget(URI uri, List<InetAddress> addresses) {
    }

    private static final class PinnedResponse implements AutoCloseable {
        private final Socket socket;
        private final InputStream body;
        private final int status;
        private final Map<String, String> headers;
        private final boolean chunked;

        private PinnedResponse(Socket socket, InputStream body, int status,
                               Map<String, String> headers, boolean chunked) {
            this.socket = socket;
            this.body = body;
            this.status = status;
            this.headers = headers;
            this.chunked = chunked;
        }

        private int status() {
            return status;
        }

        private String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }

        private InputStream body() {
            return body;
        }

        private boolean chunked() {
            return chunked;
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
