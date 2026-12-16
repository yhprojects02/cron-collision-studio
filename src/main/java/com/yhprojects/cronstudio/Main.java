package com.yhprojects.cronstudio;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yhprojects.cronstudio.CollisionEngine.JobSpec;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executors;

public final class Main {

    public static void main(String[] args) throws Exception {
        Path projectRoot = resolveProjectRoot();
        Map<String, String> dotenv = loadDotEnv(projectRoot.resolve(".env"));

        int port = Integer.parseInt(getConfig("PORT", dotenv, "8080"));
        String dbUrl = getConfig("DATABASE_URL", dotenv, "");

        Path publicDir = projectRoot.resolve("public").toAbsolutePath().normalize();
        Path migrationPath = projectRoot.resolve("migrations/001_init.sql").toAbsolutePath().normalize();

        CollisionEngine engine = new CollisionEngine();
        AuditStore store = new AuditStore(dbUrl, migrationPath);

        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.setExecutor(Executors.newFixedThreadPool(8));

        server.createContext("/api/health", ex -> {
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                sendJson(ex, 405, Map.of("error", "Method not allowed"));
                return;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", "ok");
            body.put("storageMode", store.storageMode());
            body.put("schema", store.schemaName());
            body.put("engine", "java17-cron-collision-studio");
            sendJson(ex, 200, body);
        });

        server.createContext("/api/presets", ex -> {
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                sendJson(ex, 405, Map.of("error", "Method not allowed"));
                return;
            }
            sendJson(ex, 200, Map.of("presets", Presets.all()));
        });

        server.createContext("/api/history", ex -> {
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                sendJson(ex, 405, Map.of("error", "Method not allowed"));
                return;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("storageMode", store.storageMode());
            body.put("audits", store.listRecentAudits(15));
            sendJson(ex, 200, body);
        });

        server.createContext("/api/analyze", ex -> {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                sendJson(ex, 405, Map.of("error", "Method not allowed"));
                return;
            }
            try {
                Map<String, Object> payload = JsonUtil.parseObject(readBody(ex));
                String presetId = JsonUtil.asString(payload.get("presetId"), "custom");
                String fleetName = JsonUtil.asString(payload.get("fleetName"), "Custom Fleet");
                int horizonHours = JsonUtil.asInt(payload.get("horizonHours"), 24);
                int overlapWindowMin = JsonUtil.asInt(payload.get("overlapWindowMin"), 5);
                String startStr = JsonUtil.asString(payload.get("windowStartUtc"), "");
                Instant windowStart = startStr.isBlank() ? Instant.now() : Instant.parse(startStr);

                List<JobSpec> jobs = parseJobs(payload.get("jobs"));
                if (jobs.isEmpty()) {
                    sendJson(ex, 422, Map.of("error", "Provide at least one cron job to analyze"));
                    return;
                }

                Map<String, Object> result = engine.analyze(fleetName, jobs, windowStart, horizonHours, overlapWindowMin);
                if (JsonUtil.asBool(payload.get("save"), true)) {
                    store.saveAudit(presetId, result);
                }
                result.put("storageMode", store.storageMode());
                sendJson(ex, 200, result);
            } catch (Exception err) {
                sendJson(ex, 400, Map.of("error", err.getMessage() != null ? err.getMessage() : "Invalid request"));
            }
        });

        server.createContext("/api/stagger", ex -> {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                sendJson(ex, 405, Map.of("error", "Method not allowed"));
                return;
            }
            try {
                Map<String, Object> payload = JsonUtil.parseObject(readBody(ex));
                String fleetName = JsonUtil.asString(payload.get("fleetName"), "Staggered Fleet");
                int horizonHours = JsonUtil.asInt(payload.get("horizonHours"), 24);
                int overlapWindowMin = JsonUtil.asInt(payload.get("overlapWindowMin"), 5);
                String startStr = JsonUtil.asString(payload.get("windowStartUtc"), "");
                Instant windowStart = startStr.isBlank() ? Instant.now() : Instant.parse(startStr);

                List<JobSpec> jobs = parseJobs(payload.get("jobs"));
                List<JobSpec> staggered = engine.computeStaggeredFleet(jobs);
                Map<String, Object> result = engine.analyze(fleetName + " (Staggered)", staggered, windowStart, horizonHours, overlapWindowMin);
                result.put("jobs", staggered.stream().map(JobSpec::toMap).toList());
                result.put("storageMode", store.storageMode());
                sendJson(ex, 200, result);
            } catch (Exception err) {
                sendJson(ex, 400, Map.of("error", err.getMessage() != null ? err.getMessage() : "Invalid request"));
            }
        });

        server.createContext("/", ex -> serveStatic(ex, publicDir));

        server.start();
        System.out.println("Cron Collision Studio listening on http://0.0.0.0:" + port
                + " (storageMode=" + store.storageMode() + ")");
    }

    @SuppressWarnings("unchecked")
    private static List<JobSpec> parseJobs(Object rawJobs) {
        if (!(rawJobs instanceof List<?> list)) return List.of();
        List<JobSpec> jobs = new ArrayList<>();
        int idx = 1;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) continue;
            Map<String, Object> jm = (Map<String, Object>) m;
            String id = JsonUtil.asString(jm.get("id"), "job-" + idx++);
            String name = JsonUtil.asString(jm.get("name"), id);
            String cron = JsonUtil.asString(jm.get("cron"), "0 * * * *");
            String tz = JsonUtil.asString(jm.get("timezone"), "UTC");
            int dur = Math.max(1, JsonUtil.asInt(jm.get("durationMin"), 5));
            int weight = Math.max(1, Math.min(10, JsonUtil.asInt(jm.get("weight"), 2)));
            String pool = JsonUtil.asString(jm.get("resourcePool"), "default-pool");
            boolean enabled = JsonUtil.asBool(jm.get("enabled"), true);
            jobs.add(new JobSpec(id, name, cron, tz, dur, weight, pool, enabled));
        }
        return jobs;
    }

    private static void serveStatic(HttpExchange ex, Path publicDir) throws IOException {
        String reqPath = ex.getRequestURI().getPath();
        if (reqPath == null || reqPath.equals("/") || reqPath.isBlank()) reqPath = "/index.html";
        Path target = publicDir.resolve(reqPath.substring(1)).normalize();
        if (!target.startsWith(publicDir) || !Files.isRegularFile(target)) {
            sendJson(ex, 404, Map.of("error", "Not found"));
            return;
        }
        byte[] bytes = Files.readAllBytes(target);
        ex.getResponseHeaders().set("Content-Type", contentType(target.getFileName().toString()));
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }

    private static String contentType(String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html")) return "text/html; charset=utf-8";
        if (lower.endsWith(".css")) return "text/css; charset=utf-8";
        if (lower.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    private static String readBody(HttpExchange ex) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] bytes = JsonUtil.stringify(payload).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }

    private static Path resolveProjectRoot() {
        Path cwd = Paths.get("").toAbsolutePath();
        if (Files.isDirectory(cwd.resolve("public"))) return cwd;
        Path parent = cwd.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("public"))) return parent;
        return cwd;
    }

    private static Map<String, String> loadDotEnv(Path envPath) {
        Map<String, String> map = new HashMap<>();
        if (!Files.isRegularFile(envPath)) return map;
        try {
            for (String line : Files.readAllLines(envPath, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("=")) continue;
                String[] kv = trimmed.split("=", 2);
                map.put(kv[0].trim(), kv[1].trim().replaceAll("^[\"']|[\"']$", ""));
            }
        } catch (IOException ignored) {}
        return map;
    }

    private static String getConfig(String key, Map<String, String> dotenv, String fallback) {
        String envVal = System.getenv(key);
        if (envVal != null && !envVal.isBlank()) return envVal;
        String fileVal = dotenv.get(key);
        if (fileVal != null && !fileVal.isBlank()) return fileVal;
        return fallback;
    }
}
