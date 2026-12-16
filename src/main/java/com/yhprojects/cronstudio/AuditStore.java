package com.yhprojects.cronstudio;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;

public final class AuditStore {

    private static final String SCHEMA = "cron_collision_studio";
    private final String jdbcUrl;
    private final String dbUser;
    private final String dbPassword;
    private volatile String storageMode = "memory";
    private final Deque<Map<String, Object>> memoryAudits = new ArrayDeque<>();
    private int memorySeq = 1;

    public AuditStore(String databaseUrl, Path migrationPath) {
        String parsedUrl = null;
        String parsedUser = null;
        String parsedPass = null;

        if (databaseUrl != null && !databaseUrl.isBlank()) {
            try {
                if (databaseUrl.startsWith("jdbc:")) {
                    parsedUrl = databaseUrl;
                } else if (databaseUrl.startsWith("postgres://") || databaseUrl.startsWith("postgresql://")) {
                    URI uri = URI.create(databaseUrl);
                    String userInfo = uri.getRawUserInfo();
                    if (userInfo != null && !userInfo.isBlank()) {
                        String[] creds = userInfo.split(":", 2);
                        parsedUser = URLDecoder.decode(creds[0], StandardCharsets.UTF_8);
                        parsedPass = creds.length > 1 ? URLDecoder.decode(creds[1], StandardCharsets.UTF_8) : "";
                    }
                    String host = uri.getHost();
                    int port = uri.getPort() > 0 ? uri.getPort() : 5432;
                    String path = uri.getPath() != null ? uri.getPath() : "/postgres";
                    String query = uri.getQuery();
                    parsedUrl = "jdbc:postgresql://" + host + ":" + port + path
                            + (query != null && !query.isBlank() ? "?" + query : "");
                }
            } catch (Exception ex) {
                System.err.println("[AuditStore] Failed to parse DATABASE_URL, falling back to memory: " + ex.getMessage());
            }
        }

        this.jdbcUrl = parsedUrl;
        this.dbUser = parsedUser;
        this.dbPassword = parsedPass;

        if (this.jdbcUrl != null) {
            tryInitPostgres(migrationPath);
        }
    }

    private void tryInitPostgres(Path migrationPath) {
        try {
            Class.forName("org.postgresql.Driver");
            DriverManager.setLoginTimeout(4);
            try (Connection conn = openConnection()) {
                if (Files.isRegularFile(migrationPath)) {
                    String sql = Files.readString(migrationPath, StandardCharsets.UTF_8);
                    try (Statement st = conn.createStatement()) {
                        st.execute(sql);
                    }
                }
                this.storageMode = "postgres";
                System.out.println("[AuditStore] Connected to PostgreSQL schema: " + SCHEMA);
            }
        } catch (Exception ex) {
            this.storageMode = "memory";
            System.err.println("[AuditStore] PostgreSQL unreachable, running in memory fallback mode: " + ex.getMessage());
        }
    }

    private Connection openConnection() throws SQLException {
        Properties props = new Properties();
        if (dbUser != null) props.setProperty("user", dbUser);
        if (dbPassword != null) props.setProperty("password", dbPassword);
        props.setProperty("connectTimeout", "4");
        props.setProperty("socketTimeout", "8");
        return DriverManager.getConnection(jdbcUrl, props);
    }

    public String storageMode() { return storageMode; }
    public String schemaName() { return SCHEMA; }

    @SuppressWarnings("unchecked")
    public void saveAudit(String presetId, Map<String, Object> analysisResult) {
        Map<String, Object> counts = (Map<String, Object>) analysisResult.getOrDefault("counts", Map.of());
        String fleetName = JsonUtil.asString(analysisResult.get("fleetName"), "Custom Fleet");
        String verdict = JsonUtil.asString(analysisResult.get("verdict"), "WINDOW_CLEAR");
        List<?> summaries = (List<?>) analysisResult.getOrDefault("jobSummaries", List.of());
        int jobCount = summaries.size();
        int totalRuns = JsonUtil.asInt(counts.get("totalRuns"), 0);
        int peakConc = JsonUtil.asInt(counts.get("peakConcurrency"), 0);
        int exactColl = JsonUtil.asInt(counts.get("exactCollisions"), 0);
        int nearMiss = JsonUtil.asInt(counts.get("nearMisses"), 0);
        int horizon = JsonUtil.asInt(analysisResult.get("horizonHours"), 24);
        int overlap = JsonUtil.asInt(analysisResult.get("overlapWindowMin"), 5);

        if ("postgres".equals(storageMode)) {
            String sql = "INSERT INTO " + SCHEMA + ".schedule_audits "
                    + "(preset_id, fleet_name, verdict, job_count, total_runs, peak_concurrency, exact_collisions, near_misses, horizon_hours, overlap_window_min) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
            try (Connection conn = openConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, presetId);
                ps.setString(2, fleetName);
                ps.setString(3, verdict);
                ps.setInt(4, jobCount);
                ps.setInt(5, totalRuns);
                ps.setInt(6, peakConc);
                ps.setInt(7, exactColl);
                ps.setInt(8, nearMiss);
                ps.setInt(9, horizon);
                ps.setInt(10, overlap);
                ps.executeUpdate();
                return;
            } catch (Exception ex) {
                System.err.println("[AuditStore] Write failed, recording to memory fallback: " + ex.getMessage());
            }
        }

        synchronized (memoryAudits) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", memorySeq++);
            row.put("preset_id", presetId);
            row.put("fleet_name", fleetName);
            row.put("verdict", verdict);
            row.put("job_count", jobCount);
            row.put("total_runs", totalRuns);
            row.put("peak_concurrency", peakConc);
            row.put("exact_collisions", exactColl);
            row.put("near_misses", nearMiss);
            row.put("horizon_hours", horizon);
            row.put("overlap_window_min", overlap);
            row.put("created_at", Instant.now().toString());
            memoryAudits.addFirst(row);
            while (memoryAudits.size() > 25) memoryAudits.removeLast();
        }
    }

    public List<Map<String, Object>> listRecentAudits(int limit) {
        int safeLimit = Math.max(1, Math.min(50, limit));
        if ("postgres".equals(storageMode)) {
            String sql = "SELECT id, preset_id, fleet_name, verdict, job_count, total_runs, "
                    + "peak_concurrency, exact_collisions, near_misses, horizon_hours, overlap_window_min, created_at "
                    + "FROM " + SCHEMA + ".schedule_audits ORDER BY created_at DESC LIMIT ?";
            try (Connection conn = openConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, safeLimit);
                List<Map<String, Object>> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("id", rs.getInt("id"));
                        row.put("preset_id", rs.getString("preset_id"));
                        row.put("fleet_name", rs.getString("fleet_name"));
                        row.put("verdict", rs.getString("verdict"));
                        row.put("job_count", rs.getInt("job_count"));
                        row.put("total_runs", rs.getInt("total_runs"));
                        row.put("peak_concurrency", rs.getInt("peak_concurrency"));
                        row.put("exact_collisions", rs.getInt("exact_collisions"));
                        row.put("near_misses", rs.getInt("near_misses"));
                        row.put("horizon_hours", rs.getInt("horizon_hours"));
                        row.put("overlap_window_min", rs.getInt("overlap_window_min"));
                        Timestamp ts = rs.getTimestamp("created_at");
                        row.put("created_at", ts != null ? ts.toInstant().toString() : Instant.now().toString());
                        out.add(row);
                    }
                }
                return out;
            } catch (Exception ex) {
                System.err.println("[AuditStore] Read failed, returning memory fallback: " + ex.getMessage());
            }
        }

        synchronized (memoryAudits) {
            return memoryAudits.stream().limit(safeLimit).toList();
        }
    }
}
