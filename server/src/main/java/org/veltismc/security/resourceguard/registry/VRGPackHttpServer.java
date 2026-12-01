package org.veltismc.security.resourceguard.registry;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.intake.StagedContent;

/**
 * Serves only approved, immutable staged bytes. This is what guarantees that a
 * client downloads the exact content VRG scanned instead of a mutable remote URL.
 */
public final class VRGPackHttpServer {

    private static final Pattern PACK_PATH = Pattern.compile("/vrg/packs/([a-f0-9]{64})");

    private final HttpServer server;
    private final ExecutorService workers;
    private final String publicBase;
    private final Path stagingRoot;
    private final long maxPackBytes;
    private final java.util.function.Function<String, ApprovedResourcePack> lookup;

    public VRGPackHttpServer(VRGConfig config, Path stagingRoot,
                             java.util.function.Function<String, ApprovedResourcePack> lookup)
            throws IOException {
        this.stagingRoot = stagingRoot;
        this.maxPackBytes = config.limits().maxPackBytes();
        this.lookup = lookup;
        InetSocketAddress address = new InetSocketAddress(
                config.distributionBindAddress(), config.distributionPort());
        this.server = HttpServer.create(address, 0);
        this.server.createContext("/vrg/packs", new PackHandler());
        this.workers = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "vrg-distribution");
            thread.setDaemon(true);
            return thread;
        });
        this.server.setExecutor(workers);
        this.server.start();
        String base = config.distributionPublicBaseUrl();
        if (base == null || base.isBlank()) {
            String host = config.distributionBindAddress().equals("0.0.0.0")
                    ? java.net.InetAddress.getLoopbackAddress().getHostAddress()
                    : config.distributionBindAddress();
            base = "http://" + host + ":" + server.getAddress().getPort();
        }
        this.publicBase = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    public String urlFor(String sha256) {
        return publicBase + "/vrg/packs/" + sha256;
    }

    public void stop() {
        server.stop(0);
        workers.shutdownNow();
    }

    private final class PackHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                String path = exchange.getRequestURI().getRawPath();
                var matcher = PACK_PATH.matcher(path);
                if (!matcher.matches()
                        || (!exchange.getRequestMethod().equals("GET")
                        && !exchange.getRequestMethod().equals("HEAD"))) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                String sha = matcher.group(1);
                ApprovedResourcePack approved = lookup.apply(sha);
                if (approved == null || !approved.sha256().equals(sha)) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                Path file = stagingRoot.resolve(sha).resolve("content.zip").toAbsolutePath().normalize();
                if (!file.startsWith(stagingRoot.toAbsolutePath().normalize())) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                byte[] bytes;
                try {
                    bytes = StagedContent.readVerified(file, sha, maxPackBytes);
                } catch (IOException e) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "application/zip");
                exchange.getResponseHeaders().set("Cache-Control", "private, no-transform");
                exchange.sendResponseHeaders(200,
                        exchange.getRequestMethod().equals("HEAD") ? -1 : bytes.length);
                if (exchange.getRequestMethod().equals("GET")) {
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(bytes);
                    }
                }
            } finally {
                exchange.close();
            }
        }
    }
}
