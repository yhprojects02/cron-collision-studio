package com.yhprojects.cronstudio;

import com.yhprojects.cronstudio.CollisionEngine.JobSpec;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;

public final class EngineTest {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean condition) {
        if (condition) { System.out.println("[PASS] " + name); passed++; }
        else { System.out.println("[FAIL] " + name); failed++; }
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) {
        CronExpression unix = CronExpression.parse("*/15 * * * *");
        List<Instant> hits = unix.enumerateInstants(
                Instant.parse("2026-12-16T00:00:00Z"),
                Instant.parse("2026-12-16T01:00:00Z"),
                ZoneId.of("UTC"), 100);
        check("5-field */15 fires 4 times per hour", hits.size() == 4);
        check("5-field converts to 6-field Spring cron", unix.toSpringCron().equals("0 */15 * * * *"));

        CronExpression spring = CronExpression.parse("0 0 0 * * *");
        check("6-field Spring cron recognized", spring.isSixField());
        check("6-field converts cleanly to 5-field Unix cron", spring.toUnixCron().equals("0 0 * * *"));

        CronExpression midnight = CronExpression.parse("0 0 * * *");
        check("Minute offset shifts exact minute cleanly", midnight.withMinuteOffset(17).equals("17 0 * * *"));
        check("Minute offset shifts */15 into offset range", unix.withMinuteOffset(7).equals("7-59/15 * * * *"));

        check("Presets::all returns 4 realistic scenarios", Presets.all().size() == 4);

        CollisionEngine engine = new CollisionEngine();
        List<JobSpec> stormJobs = List.of(
                new JobSpec("a", "MyInvois", "0 0 * * *", "Asia/Kuala_Lumpur", 12, 4, "postgres-primary", true),
                new JobSpec("b", "DuitNow", "0 0 * * *", "Asia/Kuala_Lumpur", 15, 5, "postgres-primary", true),
                new JobSpec("c", "Ledger Roll", "0 16 * * *", "UTC", 10, 5, "postgres-primary", true)
        );
        Map<String, Object> stormRes = engine.analyze("MY/SG Storm", stormJobs, Instant.parse("2026-12-16T00:00:00Z"), 24, 5);
        Map<String, Object> stormCounts = (Map<String, Object>) stormRes.get("counts");
        check("MYT 00:00 and UTC 16:00 detected as exact storm", "STORM_DETECTED".equals(stormRes.get("verdict")));
        check("Peak concurrency reaches 3 on midnight collision", ((Integer) stormCounts.get("peakConcurrency")) == 3);
        check("Exact collisions >= 1 recorded", ((Integer) stormCounts.get("exactCollisions")) >= 1);

        List<JobSpec> staggered = engine.computeStaggeredFleet(stormJobs);
        Map<String, Object> staggeredRes = engine.analyze("MY/SG Staggered", staggered, Instant.parse("2026-12-16T00:00:00Z"), 24, 5);
        Map<String, Object> staggeredCounts = (Map<String, Object>) staggeredRes.get("counts");
        check("Auto-stagger drops exact collisions to 0", ((Integer) staggeredCounts.get("exactCollisions")) == 0);
        check("Auto-stagger lowers peak concurrency below 3", ((Integer) staggeredCounts.get("peakConcurrency")) < 3);

        List<JobSpec> cleanJobs = List.of(
                new JobSpec("c1", "Job One", "7 0 * * *", "Asia/Kuala_Lumpur", 5, 2, "db", true),
                new JobSpec("c2", "Job Two", "37 0 * * *", "Asia/Kuala_Lumpur", 5, 2, "db", true)
        );
        Map<String, Object> cleanRes = engine.analyze("Clean Fleet", cleanJobs, Instant.parse("2026-12-16T00:00:00Z"), 24, 5);
        check("Spaced fleet returns WINDOW_CLEAR", "WINDOW_CLEAR".equals(cleanRes.get("verdict")));

        String springOut = (String) stormRes.get("springExport");
        String k8sOut = (String) stormRes.get("k8sExport");
        check("Spring export contains @Scheduled annotation", springOut.contains("@Scheduled(cron ="));
        check("K8s export contains kind: CronJob and concurrencyPolicy: Forbid",
                k8sOut.contains("kind: CronJob") && k8sOut.contains("concurrencyPolicy: Forbid"));

        Map<String, Object> parsed = JsonUtil.parseObject(JsonUtil.stringify(stormRes));
        check("JsonUtil round-trips full analysis payload", "STORM_DETECTED".equals(parsed.get("verdict")));

        System.out.println("\nSummary: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
