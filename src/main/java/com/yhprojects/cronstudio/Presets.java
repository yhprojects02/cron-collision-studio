package com.yhprojects.cronstudio;

import com.yhprojects.cronstudio.CollisionEngine.JobSpec;
import java.util.*;

public final class Presets {

    private Presets() {}

    public static List<Map<String, Object>> all() {
        List<Map<String, Object>> list = new ArrayList<>();

        list.add(preset(
                "mysg-midnight-storm",
                "MY/SG Fintech Midnight Storm",
                "Five nightly finance, MyInvois, and backup jobs independently scheduled for midnight MYT/SGT (16:00 UTC), causing a 5-way database lock storm.",
                "2026-12-16T00:00:00Z", 24, 5,
                List.of(
                        new JobSpec("myinvois-batch", "MyInvois E-Invoice Submission", "0 0 * * *", "Asia/Kuala_Lumpur", 12, 4, "postgres-primary", true),
                        new JobSpec("duitnow-recon", "DuitNow Settlement Reconcile", "0 0 * * *", "Asia/Kuala_Lumpur", 15, 5, "postgres-primary", true),
                        new JobSpec("sg-fx-close", "SGX FX Rate Snapshot", "0 0 * * *", "Asia/Singapore", 6, 3, "postgres-primary", true),
                        new JobSpec("ledger-roll", "Daily Ledger Rollover", "0 16 * * *", "UTC", 10, 5, "postgres-primary", true),
                        new JobSpec("pg-wal-snap", "Nightly Analytics Materialize", "0 0 * * *", "Asia/Kuala_Lumpur", 18, 4, "analytics-replica", true),
                        new JobSpec("token-prune", "Expired OAuth Token Prune", "*/30 * * * *", "UTC", 2, 1, "redis-session", true)
                )
        ));

        list.add(preset(
                "dst-drift-trap",
                "US/EU DST Transition Trap",
                "Jobs anchored in America/New_York and Europe/London collide with fixed UTC jobs right after daylight saving shift.",
                "2026-03-08T00:00:00Z", 48, 5,
                List.of(
                        new JobSpec("us-billing", "US Stripe Invoice Charge", "0 2 * * *", "America/New_York", 10, 5, "billing-db", true),
                        new JobSpec("eu-vat-sync", "UK HMRC VAT Export", "0 7 * * *", "Europe/London", 8, 4, "billing-db", true),
                        new JobSpec("utc-payout", "Global Partner Payout Sweep", "0 7 * * *", "UTC", 12, 5, "billing-db", true),
                        new JobSpec("kl-morning", "APAC Morning Digest", "5 15 * * *", "Asia/Kuala_Lumpur", 5, 2, "mail-worker", true),
                        new JobSpec("search-reindex", "Catalog Search Delta Sync", "0 */6 * * *", "UTC", 7, 3, "opensearch", true)
                )
        ));

        list.add(preset(
                "k8s-quarter-hour-burst",
                "K8s Quarter-Hour Burst",
                "Spring @Scheduled 6-field and K8s CronJobs all aligned on :00, :15, :30, :45 causing recurring CPU throttling every 15 minutes.",
                "2026-12-16T00:00:00Z", 24, 3,
                List.of(
                        new JobSpec("inventory-sync", "ERP Inventory Delta Pull", "0 */15 * * * *", "Asia/Kuala_Lumpur", 4, 3, "erp-api", true),
                        new JobSpec("webhook-retry", "Dead-Letter Webhook Sweeper", "0 */15 * * * *", "UTC", 3, 2, "postgres-primary", true),
                        new JobSpec("cache-warm", "Product Price Cache Warmer", "*/15 * * * *", "Asia/Singapore", 4, 3, "redis-cluster", true),
                        new JobSpec("sla-check", "Support SLA Breach Scanner", "0 */30 * * * *", "Asia/Kuala_Lumpur", 2, 2, "postgres-primary", true),
                        new JobSpec("metrics-rollup", "Prometheus Billing Rollup", "0 * * * *", "UTC", 6, 4, "analytics-replica", true)
                )
        ));

        list.add(preset(
                "clean-staggered-fleet",
                "Clean Staggered Fleet",
                "Well-spaced production schedule using prime minute offsets so peak concurrency stays at 1 across the entire 24-hour window.",
                "2026-12-16T00:00:00Z", 24, 5,
                List.of(
                        new JobSpec("myinvois-clean", "MyInvois E-Invoice Batch", "7 0 * * *", "Asia/Kuala_Lumpur", 8, 3, "postgres-primary", true),
                        new JobSpec("recon-clean", "Settlement Reconcile", "29 0 * * *", "Asia/Kuala_Lumpur", 10, 4, "postgres-primary", true),
                        new JobSpec("backup-clean", "Nightly Snapshot Export", "53 1 * * *", "Asia/Singapore", 12, 3, "analytics-replica", true),
                        new JobSpec("digest-clean", "Morning Ops Briefing", "17 8 * * *", "Asia/Kuala_Lumpur", 4, 1, "mail-worker", true)
                )
        ));

        return list;
    }

    private static Map<String, Object> preset(
            String id, String label, String summary,
            String windowStartUtc, int horizonHours, int overlapWindowMin, List<JobSpec> jobs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("label", label);
        m.put("summary", summary);
        m.put("windowStartUtc", windowStartUtc);
        m.put("horizonHours", horizonHours);
        m.put("overlapWindowMin", overlapWindowMin);
        m.put("jobs", jobs.stream().map(JobSpec::toMap).toList());
        return m;
    }
}
