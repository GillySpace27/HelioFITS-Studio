package org.helioviewer.jhv.io.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import javax.annotation.Nullable;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.helioviewer.jhv.activity.Activity;
import org.helioviewer.jhv.activity.Driver;
import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.gui.registry.CommandRegistry;
import org.helioviewer.jhv.gui.registry.CommandSpec;
import org.helioviewer.jhv.gui.registry.Dispatch;
import org.helioviewer.jhv.io.Directories;

import org.json.JSONException;
import org.json.JSONObject;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The local API: the command registry over HTTP on this computer, for the heliofits Python client,
 * the heliofits-mcp server and any script. Off by default; the setting "api.enabled" turns it on.
 *
 * <p>How it is reached: Studio listens on 127.0.0.1 at a port the system picks and writes
 * {@code ~/HFStudio/api.json} ({@code port}, {@code token}, {@code pid}), readable by this user
 * only where the file system can say so. A call is a JSON-RPC 2.0 request POSTed to {@code /rpc}
 * with {@code Authorization: Bearer <token>}; the token is new each run, so a client reads the
 * file again when it is refused. The Host header must name this computer, so a web page cannot
 * reach the port through a DNS name it controls.
 *
 * <p>Methods: {@code commands.list} answers the registry as an MCP tools list ({@code tools});
 * {@code commands.invoke} with {@code id} and {@code args} runs one command through
 * {@link Dispatch}. An error carries {@code data.kind}: unknown-command, invalid-arguments,
 * disabled, failed, or declined when a destructive command was put to the person and refused
 * (setting "api.confirmDestructive", on by default). The verbs are the registry's; this adds none.
 */
public final class LocalApi {

    public static final String ENABLED = "api.enabled";
    public static final String CONFIRM = "api.confirmDestructive";
    /** The header a client names itself in: "pyheliofits/1.0", "heliofits-mcp/1.0; Claude Desktop". Optional. */
    public static final String CLIENT_HEADER = "X-HFS-Client";
    static final int MAX_BODY = 1 << 20;

    /** Asks the person about a destructive command; on the event thread. */
    @FunctionalInterface
    public interface Confirmer {
        boolean confirm(CommandSpec spec, JSONObject args);
    }

    /** Where this run listens, and the file that says so. */
    public record Endpoint(int port, String token, Path file) {}

    private static final AtomicReference<Confirmer> confirmer = new AtomicReference<>(LocalApi::askInDialog);
    private static final AtomicReference<HttpServer> server = new AtomicReference<>();
    private static final AtomicReference<Endpoint> endpoint = new AtomicReference<>();
    private static final Thread cleanup = new Thread(LocalApi::removeFile, "HFS-LocalApiCleanup");

    private LocalApi() {}

    public static boolean isEnabled() {
        return Boolean.parseBoolean(Settings.getProperty(ENABLED));
    }

    /** Whether anything is put to the person at all: false only at "Allow everything". */
    public static boolean confirmsDestructive() {
        return ApiPermission.level() != ApiPermission.Level.ALL;
    }

    /** The settings' switch: remembers the choice and starts or stops now. */
    public static void setEnabled(boolean on) {
        Settings.setProperty(ENABLED, Boolean.toString(on));
        if (on)
            startLogged();
        else
            stop();
    }

    public static void setConfirmsDestructive(boolean on) {
        ApiPermission.setLevel(on ? ApiPermission.Level.REMOVALS : ApiPermission.Level.ALL);
    }

    /** At start-up: listen when the setting says so. */
    public static void startIfEnabled() {
        if (isEnabled())
            startLogged();
    }

    private static void startLogged() {
        try {
            start();
        } catch (IOException e) {
            Log.warn("Local API could not start", e);
        }
    }

    public static Path endpointFile() {
        return Path.of(Directories.HOME.getPath(), "api.json");
    }

    @Nullable
    public static Endpoint endpoint() {
        return endpoint.get();
    }

    /** Listen (again, if already listening nothing changes) and write the endpoint file. */
    public static synchronized Endpoint start() throws IOException {
        Endpoint running = endpoint.get();
        if (running != null)
            return running;
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        String token = HexFormat.of().formatHex(secret);
        HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8);
        http.createContext("/rpc", exchange -> serve(exchange, token));
        http.createContext("/stop", exchange -> stopAll(exchange, token));
        ExecutorService pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "HFS-LocalApi");
            t.setDaemon(true);
            return t;
        });
        http.setExecutor(pool);
        http.start();
        int port = http.getAddress().getPort();
        Path file = endpointFile();
        Files.createDirectories(file.getParent());
        JSONObject json = new JSONObject().put("port", port).put("token", token).put("pid", ProcessHandle.current().pid())
                .put("protocol", "hfstudio-api/1");
        Files.writeString(file, json.toString(1) + "\n");
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException e) {
            // Windows: the home folder is the person's own already
        }
        Endpoint ep = new Endpoint(port, token, file);
        server.set(http);
        endpoint.set(ep);
        try {
            Runtime.getRuntime().addShutdownHook(cleanup);
        } catch (IllegalArgumentException | IllegalStateException e) {
            // already attached, or shutting down
        }
        Log.info("Local API listening on 127.0.0.1:" + port + " (" + file + ")");
        return ep;
    }

    public static synchronized void stop() {
        HttpServer http = server.getAndSet(null);
        if (http != null)
            http.stop(0);
        endpoint.set(null);
        removeFile();
    }

    private static void removeFile() {
        try {
            Files.deleteIfExists(endpointFile());
        } catch (IOException e) {
            Log.warn("Could not remove " + endpointFile(), e);
        }
    }

    /** For a check: what stands in for the dialog. Returns the previous one. */
    public static Confirmer setConfirmer(Confirmer c) {
        return confirmer.getAndSet(c);
    }

    // HTTP ----------------------------------------------------------------------------------------

    private static void serve(HttpExchange exchange, String token) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                reply(exchange, 405, "{\"error\":\"POST a JSON-RPC request\"}");
                return;
            }
            String host = exchange.getRequestHeaders().getFirst("Host");
            if (!localHost(host)) {
                reply(exchange, 403, "{\"error\":\"this API answers this computer only\"}");
                return;
            }
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!bearerMatches(auth, token)) {
                reply(exchange, 401, "{\"error\":\"the token in ~/HFStudio/api.json is needed\"}");
                return;
            }
            int port = exchange.getRemoteAddress().getPort();
            org.helioviewer.jhv.activity.Peer.lookUp(port); // who is at the other end, while the socket is open: once per connection
            byte[] body;
            try (InputStream in = exchange.getRequestBody()) {
                body = in.readNBytes(MAX_BODY + 1);
            }
            if (body.length > MAX_BODY) {
                reply(exchange, 413, "{\"error\":\"request too large\"}");
                return;
            }
            JSONObject request;
            try {
                request = new JSONObject(new String(body, StandardCharsets.UTF_8));
            } catch (JSONException e) {
                reply(exchange, 200, error(JSONObject.NULL, -32700, "not JSON: " + e.getMessage(), "failed").toString());
                return;
            }
            JSONObject response;
            try {
                response = handle(request, exchange.getRequestHeaders().getFirst(CLIENT_HEADER), port);
            } catch (RuntimeException e) { // a failure Dispatch did not translate; the caller still gets an answer
                Log.warn("Local API request failed", e);
                response = error(request.opt("id") == null ? JSONObject.NULL : request.opt("id"), -32000, String.valueOf(e.getMessage()), "failed");
            }
            reply(exchange, 200, response.toString());
        }
    }

    /**
     * Cancel every load and download. Served on this thread, never handed to the event thread, so
     * it works when the window does not answer. Same host and token checks as /rpc.
     */
    private static void stopAll(HttpExchange exchange, String token) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                reply(exchange, 405, "{\"error\":\"POST to stop everything\"}");
                return;
            }
            if (!localHost(exchange.getRequestHeaders().getFirst("Host"))) {
                reply(exchange, 403, "{\"error\":\"this API answers this computer only\"}");
                return;
            }
            if (!bearerMatches(exchange.getRequestHeaders().getFirst("Authorization"), token)) {
                reply(exchange, 401, "{\"error\":\"the token in ~/HFStudio/api.json is needed\"}");
                return;
            }
            org.helioviewer.jhv.activity.Watchdog.stopped(); // nothing new starts until the person resumes
            int n = org.helioviewer.jhv.layers.LoadStop.cancelAll();
            Log.warn("Stop everything from the local API: " + n + " load(s) cancelled, new fetches held");
            reply(exchange, 200, new JSONObject().put("cancelled", n).put("paused", true).toString());
        }
    }

    private static void reply(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    static boolean localHost(@Nullable String host) {
        if (host == null)
            return false;
        String h = host.toLowerCase(java.util.Locale.ROOT).trim();
        if (h.startsWith("[")) { // an IPv6 literal, then maybe a port
            int end = h.indexOf(']');
            if (end < 0)
                return false;
            h = h.substring(0, end + 1);
        } else {
            int colon = h.indexOf(':');
            if (colon >= 0)
                h = h.substring(0, colon);
        }
        return h.equals("127.0.0.1") || h.equals("localhost") || h.equals("[::1]");
    }

    static boolean bearerMatches(@Nullable String auth, String token) {
        if (auth == null || !auth.startsWith("Bearer "))
            return false;
        byte[] given = auth.substring("Bearer ".length()).trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(given, token.getBytes(StandardCharsets.UTF_8));
    }

    // JSON-RPC ------------------------------------------------------------------------------------

    /** One JSON-RPC 2.0 request to its response; the transport is not involved, so a check calls it directly. */
    public static JSONObject handle(JSONObject request) {
        return handle(request, null);
    }

    /**
     * As {@link #handle(JSONObject)}, for a caller that named itself in the {@code X-HFS-Client}
     * header: the name goes on the window's glow, the footer's CMD light and the activity log.
     */
    public static JSONObject handle(JSONObject request, @Nullable String client) {
        return handle(request, client, 0);
    }

    /** As {@link #handle(JSONObject, String)}, from a connection at this client port (0 for none). */
    static JSONObject handle(JSONObject request, @Nullable String client, int port) {
        Object id = request.opt("id") == null ? JSONObject.NULL : request.opt("id");
        String method = request.optString("method", "");
        JSONObject params = request.optJSONObject("params");
        if (params == null)
            params = new JSONObject();
        switch (method) {
            case "commands.list":
                Activity.event(Activity.Kind.CMD, Driver.name(client, ""), "commands.list"); // asking what exists: the light, not the glow
                return result(id, new JSONObject().put("tools", CommandRegistry.manifest().getJSONArray("tools")));
            case "commands.invoke":
                return invoke(id, params, client, port);
            default:
                return error(id, -32601, "no method '" + method + "'; commands.list and commands.invoke exist", "unknown-method");
        }
    }

    private static JSONObject invoke(Object id, JSONObject params, @Nullable String client, int port) {
        String command = params.optString("id", "");
        JSONObject args = params.optJSONObject("args");
        if (args == null)
            args = new JSONObject();
        String who = Driver.name(client, "");
        Activity.event(Activity.Kind.CMD, who, "> " + command + (args.isEmpty() ? "" : " " + args));
        Log.info("Local API: " + who + " runs " + command + (args.isEmpty() ? "" : " " + Activity.cut(args.toString())));
        Driver.begin(Driver.classify(client), who, command, port);
        long t0 = System.nanoTime();
        JSONObject answer = null;
        try {
            answer = invoke(id, command, args, who);
            return answer;
        } finally {
            Driver.end();
            JSONObject err = answer == null ? null : answer.optJSONObject("error");
            String outcome = answer == null ? "failed" : err == null ? "ok" : err.optJSONObject("data") == null ? "error" : err.getJSONObject("data").optString("kind", "error");
            Activity.event(Activity.Kind.CMD, who, String.format(java.util.Locale.ROOT, "< %s %s in %.1f s", command, outcome, (System.nanoTime() - t0) / 1e9));
        }
    }

    private static JSONObject invoke(Object id, String command, JSONObject args, String who) {
        CommandSpec spec = CommandRegistry.get(command);
        if (spec == null)
            return error(id, -32601, "no command '" + command + "'", "unknown-command");
        boolean outside = ApiPermission.writesOutsideExports(spec, args);
        if (outside || ApiPermission.asks(spec, ApiPermission.level())) {
            long now = System.nanoTime();
            int left = outside ? 0 : ApiPermission.approvedMinutesLeft(spec, who, now);
            if (left > 0) {
                Activity.event(Activity.Kind.CMD, who, "auto-approved (timed, " + left + " min left): " + command);
                Log.info("Local API: " + who + " " + command + " auto-approved by the timed approval, " + left + " min left");
            } else {
                offerTimed.set(!outside && ApiPermission.notePrompt(spec, now));
                if (!confirm(spec, args))
                    return error(id, -32002, "'" + command + "' was declined", "declined");
                int minutes = grantMinutes.getAndSet(0);
                if (minutes > 0) {
                    ApiPermission.approve(who, minutes, now);
                    Activity.event(Activity.Kind.CMD, who, "timed approval started: " + minutes + " min, every command but those that discard the whole scene");
                    Log.info("Local API: " + who + " approved its commands for " + minutes + " min");
                }
            }
        }
        Dispatch.Result r = Dispatch.invoke(command, args);
        if (r.ok())
            return result(id, r.value());
        int code = switch (r.error()) {
            case "unknown-command" -> -32601;
            case "invalid-arguments" -> -32602;
            case "disabled" -> -32001;
            default -> -32000;
        };
        return error(id, code, r.message(), r.error());
    }

    private static boolean confirm(CommandSpec spec, JSONObject args) {
        Confirmer c = confirmer.get();
        if (SwingUtilities.isEventDispatchThread())
            return c.confirm(spec, args);
        boolean[] box = {false};
        try {
            SwingUtilities.invokeAndWait(() -> box[0] = c.confirm(spec, args));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.lang.reflect.InvocationTargetException e) {
            Log.warn("Confirmation of " + spec.id() + " failed", e.getCause());
            return false;
        }
        return box[0];
    }

    /** Set before a question: the dialog offers the timed approval. Read once by the dialog. */
    private static final java.util.concurrent.atomic.AtomicBoolean offerTimed = new java.util.concurrent.atomic.AtomicBoolean();
    /** Set by an answer that ticked the timed approval: minutes, else 0. A stand-in confirmer may set it too. */
    static final java.util.concurrent.atomic.AtomicInteger grantMinutes = new java.util.concurrent.atomic.AtomicInteger();

    private static boolean askInDialog(CommandSpec spec, JSONObject args) {
        boolean offer = offerTimed.getAndSet(false);
        String text = "A script or assistant asks Studio to run \"" + spec.id() + "\": " + spec.description() + "."
                + (args.isEmpty() ? "" : "\nArguments: " + args)
                + (ApiPermission.writesOutsideExports(spec, args)
                        ? "\n\nIt writes outside your Exports folder (" + Directories.EXPORTS.getPath() + "), where it could replace a file. Allow it?"
                        : "\n\nIt changes or discards work. Allow it?")
                + "\n(Settings > General sets what is asked.)";
        javax.swing.JCheckBox timed = null;
        javax.swing.JSpinner minutes = null;
        Object message = text;
        if (offer) {
            timed = new javax.swing.JCheckBox("Approve all commands for the next");
            minutes = new javax.swing.JSpinner(new javax.swing.SpinnerNumberModel(ApiPermission.minutes(), 1, 240, 1));
            javax.swing.JPanel row = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
            row.add(timed);
            row.add(minutes);
            row.add(new javax.swing.JLabel("minutes (not removing a whole scene)"));
            javax.swing.JPanel box = new javax.swing.JPanel(new java.awt.BorderLayout(0, 8));
            box.add(new javax.swing.JLabel("<html>" + text.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br/>")), java.awt.BorderLayout.NORTH);
            box.add(row, java.awt.BorderLayout.SOUTH);
            message = box;
        }
        int answer = JOptionPane.showConfirmDialog(MainFrame.get(), message, "Local API", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer == JOptionPane.YES_OPTION && timed != null && timed.isSelected()) {
            int m = (Integer) minutes.getValue();
            ApiPermission.setMinutes(m);
            grantMinutes.set(m);
        }
        return answer == JOptionPane.YES_OPTION;
    }

    private static JSONObject result(Object id, JSONObject value) {
        return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", value);
    }

    private static JSONObject error(Object id, int code, String message, String kind) {
        return new JSONObject().put("jsonrpc", "2.0").put("id", id)
                .put("error", new JSONObject().put("code", code).put("message", message).put("data", new JSONObject().put("kind", kind)));
    }
}
