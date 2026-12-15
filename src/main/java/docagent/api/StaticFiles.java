package docagent.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Serves the built dashboard (dashboard/dist) read-only. Requests can never leave the root
 * directory; unknown paths fall back to index.html (single-page app). The page itself holds no
 * secrets: the user types the API token into it.
 */
public final class StaticFiles implements HttpHandler {

    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=UTF-8", "js", "text/javascript; charset=UTF-8",
            "css", "text/css; charset=UTF-8", "svg", "image/svg+xml", "png", "image/png",
            "ico", "image/x-icon", "json", "application/json", "woff2", "font/woff2");
    private static final String CSP = "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; "
            + "script-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'";

    private final Path root;

    /** @param root directory with index.html; not null */
    public StaticFiles(Path root) {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
    }

    /** @return true if root contains a built dashboard */
    public boolean available() {
        return Files.isRegularFile(root.resolve("index.html"));
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        try (ex) {
            String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
            if (!method.equals("GET") && !method.equals("HEAD")) {
                ex.sendResponseHeaders(405, -1);
                return;
            }
            String path = URLDecoder.decode(ex.getRequestURI().getRawPath(), StandardCharsets.UTF_8);
            Path file = resolve(path);
            if (file == null) {
                byte[] msg = "Dashboard not built. Run: cd dashboard; npm install; npm run build".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
                ex.sendResponseHeaders(404, msg.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(msg);
                }
                return;
            }
            String name = file.getFileName().toString();
            String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
            byte[] bytes = Files.readAllBytes(file);
            ex.getResponseHeaders().set("Content-Type", TYPES.getOrDefault(ext, "application/octet-stream"));
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            ex.getResponseHeaders().set("Content-Security-Policy", CSP);
            ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            ex.getResponseHeaders().set("Cache-Control", name.equals("index.html") ? "no-cache" : "max-age=3600");
            if (method.equals("HEAD")) {
                ex.sendResponseHeaders(200, -1);
                return;
            }
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    /** @return the file to serve, or null; never a path outside root */
    Path resolve(String urlPath) {
        if (urlPath.contains("\0")) {
            return null;
        }
        String rel = urlPath.startsWith("/") ? urlPath.substring(1) : urlPath;
        Path candidate = root.resolve(rel).normalize();
        if (!candidate.startsWith(root)) {
            return null;
        }
        if (Files.isRegularFile(candidate)) {
            return candidate;
        }
        Path index = root.resolve("index.html");
        return Files.isRegularFile(index) && !rel.startsWith("api/") ? index : null;
    }
}
