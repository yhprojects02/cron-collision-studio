package com.yhprojects.cronstudio;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Timezone-aware cron fleet collision detector, resource-storm analyzer,
 * auto-stagger optimizer, and Spring / Kubernetes schedule exporter.
 */
public final class CollisionEngine {

    private static final DateTimeFormatter ISO_UTC = DateTimeFormatter.ISO_INSTANT;
    private static final DateTimeFormatter SHORT_UTC = DateTimeFormatter.ofPattern("MM-dd HH:mm 'UTC'")
            .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter SHORT_MYT = DateTimeFormatter.ofPattern("HH:mm 'MYT'")
            .withZone(ZoneId.of("Asia/Kuala_Lumpur"));

    public record JobSpec(
            String id,
            String name,
            String cron,
            String timezone,
            int durationMin,
            int weight,
            String resourcePool,
            boolean enabled
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("name", name);
            m.put("cron", cron);
            m.put("timezone", timezone);
            m.put("durationMin", durationMin);
            m.put("weight", weight);
            m.put("resourcePool", resourcePool);
            m.put("enabled", enabled);
            return m;
        }
    }

    private record FiringEvent(JobSpec job, Instant startUtc, Instant endUtc) {}

    public Map<String, Object> analyze(
            String fleetName, List<JobSpec> jobs, Instant windowStartUtc, int horizonHours, int overlapWindowMin) {
        int safeHorizon = Math.max(6, Math.min(168, horizonHours));
        int safeOverlap = Math.max(0, Math.min(30, overlapWindowMin));
        Instant windowEndUtc = windowStartUtc.plus(Duration.ofHours(safeHorizon));

        List<FiringEvent> allEvents = new ArrayList<>();
        List<Map<String, Object>> jobSummaries = new ArrayList<>();
        List<String> validationErrors = new ArrayList<>();

        for (JobSpec job : jobs) {
            if (!job.enabled()) continue;
            try {
                ZoneId zone = ZoneId.of(job.timezone());
                CronExpression expr = CronExpression.parse(job.cron());
                List<Instant> instants = expr.enumerateInstants(windowStartUtc, windowEndUtc, zone, 2000);
                for (Instant inst : instants) {
                    int dur = Math.max(1, job.durationMin());
                    allEvents.add(new FiringEvent(job, inst, inst.plus(Duration.ofMinutes(dur))));
                }
                Map<String, Object> js = new LinkedHashMap<>();
                js.put("id", job.id());
                js.put("name", job.name());
                js.put("cron", job.cron());
                js.put("timezone", job.timezone());
                js.put("runsInWindow", instants.size());
                js.put("nextRunUtc", instants.isEmpty() ? null : ISO_UTC.format(instants.get(0)));
                js.put("dstActiveAtStart", zone.getRules().isDaylightSavings(windowStartUtc));
                jobSummaries.add(js);
            } catch (Exception ex) {
                validationErrors.add(job.name() + ": " + ex.getMessage());
            }
        }

        allEvents.sort(Comparator.comparing(FiringEvent::startUtc).thenComparing(e -> e.job().name()));

        int[] hourlyRuns = new int[24];
        int[] hourlyPeakConcurrency = new int[24];
        int[] hourlyPeakWeight = new int[24];

        long startMin = windowStartUtc.getEpochSecond() / 60;
        long totalMins = safeHorizon * 60L;
        int peakConcurrency = 0;
        int peakWeight = 0;
        Instant peakMomentUtc = windowStartUtc;
        List<String> peakJobNames = List.of();

        for (FiringEvent ev : allEvents) {
            int hourSlot = (int) Math.floorMod((ev.startUtc().getEpochSecond() - windowStartUtc.getEpochSecond()) / 3600, 24);
            hourlyRuns[hourSlot]++;
        }

        Map<Long, List<FiringEvent>> activeStarts = new HashMap<>();
        Map<Long, List<FiringEvent>> activeEnds = new HashMap<>();
        for (FiringEvent ev : allEvents) {
            long s = ev.startUtc().getEpochSecond() / 60;
            long e = ev.endUtc().getEpochSecond() / 60;
            activeStarts.computeIfAbsent(s, k -> new ArrayList<>()).add(ev);
            activeEnds.computeIfAbsent(e, k -> new ArrayList<>()).add(ev);
        }

        List<FiringEvent> active = new ArrayList<>();
        for (long offset = 0; offset < totalMins; offset++) {
            long curMin = startMin + offset;
            List<FiringEvent> ending = activeEnds.get(curMin);
            if (ending != null) active.removeAll(ending);
            List<FiringEvent> starting = activeStarts.get(curMin);
            if (starting != null) active.addAll(starting);

            int count = active.size();
            int weightSum = 0;
            for (FiringEvent ev : active) weightSum += ev.job().weight();

            int hourSlot = (int) ((offset / 60) % 24);
            if (count > hourlyPeakConcurrency[hourSlot]) hourlyPeakConcurrency[hourSlot] = count;
            if (weightSum > hourlyPeakWeight[hourSlot]) hourlyPeakWeight[hourSlot] = weightSum;

            if (count > peakConcurrency || (count == peakConcurrency && weightSum > peakWeight)) {
                peakConcurrency = count;
                peakWeight = weightSum;
                peakMomentUtc = Instant.ofEpochSecond(curMin * 60L);
                peakJobNames = active.stream().map(e -> e.job().name()).distinct().toList();
            }
        }

        List<Map<String, Object>> findings = new ArrayList<>();
        int exactCollisions = 0;
        int nearMisses = 0;
        Set<String> seenIncidentKeys = new HashSet<>();

        for (int i = 0; i < allEvents.size(); i++) {
            FiringEvent a = allEvents.get(i);
            List<FiringEvent> cluster = new ArrayList<>();
            cluster.add(a);
            long aStartMin = a.startUtc().getEpochSecond() / 60;

            for (int j = i + 1; j < allEvents.size(); j++) {
                FiringEvent b = allEvents.get(j);
                long diffMin = (b.startUtc().getEpochSecond() - a.startUtc().getEpochSecond()) / 60;
                boolean overlapsExecution = b.startUtc().isBefore(a.endUtc());
                if (diffMin <= safeOverlap || overlapsExecution) {
                    if (!b.job().id().equals(a.job().id())) cluster.add(b);
                } else {
                    break;
                }
            }

            if (cluster.size() >= 2) {
                List<String> distinctJobIds = cluster.stream().map(e -> e.job().id()).distinct().sorted().toList();
                if (distinctJobIds.size() < 2) continue;

                boolean hasExactMinute = cluster.stream().skip(1)
                        .anyMatch(e -> (e.startUtc().getEpochSecond() / 60) == aStartMin);
                String severity = (hasExactMinute && cluster.size() >= 3) ? "storm"
                        : (hasExactMinute ? "collision" : "near_miss");

                if (hasExactMinute) exactCollisions++;
                else nearMisses++;

                String dedupKey = severity + ":" + String.join("|", distinctJobIds);
                if (!seenIncidentKeys.add(dedupKey)) {
                    for (Map<String, Object> existing : findings) {
                        if (dedupKey.equals(existing.get("_key"))) {
                            existing.put("occurrences", ((Integer) existing.get("occurrences")) + 1);
                            break;
                        }
                    }
                    continue;
                }

                int totalClusterWeight = cluster.stream().mapToInt(e -> e.job().weight()).sum();
                Set<String> pools = new LinkedHashSet<>();
                List<String> names = new ArrayList<>();
                List<String> zones = new ArrayList<>();
                for (FiringEvent ev : cluster) {
                    pools.add(ev.job().resourcePool());
                    if (!names.contains(ev.job().name())) names.add(ev.job().name());
                    if (!zones.contains(ev.job().timezone())) zones.add(ev.job().timezone());
                }

                FiringEvent targetToShift = cluster.get(cluster.size() - 1);
                int recommendedOffset = Math.max(7, targetToShift.job().durationMin() + 4);
                String suggestedCron = CronExpression.parse(targetToShift.job().cron()).withMinuteOffset(recommendedOffset);

                Map<String, Object> finding = new LinkedHashMap<>();
                finding.put("_key", dedupKey);
                finding.put("severity", severity);
                finding.put("timestampUtc", ISO_UTC.format(a.startUtc()));
                finding.put("timestampLabel", SHORT_UTC.format(a.startUtc()) + " (" + SHORT_MYT.format(a.startUtc()) + ")");
                finding.put("jobCount", distinctJobIds.size());
                finding.put("jobs", names);
                finding.put("timezones", zones);
                finding.put("resourcePools", new ArrayList<>(pools));
                finding.put("combinedWeight", totalClusterWeight);
                finding.put("occurrences", 1);
                finding.put("impact", buildImpactText(severity, names, pools, zones, totalClusterWeight));
                finding.put("remediation", "Shift `" + targetToShift.job().name() + "` by +" + recommendedOffset
                        + "m -> `" + suggestedCron + "` (" + targetToShift.job().timezone() + ") to separate pool contention.");
                finding.put("targetJobId", targetToShift.job().id());
                finding.put("suggestedCron", suggestedCron);
                findings.add(finding);
            }
        }

        for (Map<String, Object> f : findings) f.remove("_key");

        findings.sort(Comparator
                .comparingInt((Map<String, Object> f) -> switch ((String) f.get("severity")) {
                    case "storm" -> 0;
                    case "collision" -> 1;
                    default -> 2;
                })
                .thenComparingInt(f -> -((Integer) f.get("combinedWeight"))));

        List<JobSpec> staggeredFleet = computeStaggeredFleet(jobs);
        String verdict = (exactCollisions >= 2 || peakConcurrency >= 3) ? "STORM_DETECTED"
                : ((exactCollisions >= 1 || nearMisses >= 1) ? "STAGGER_RECOMMENDED" : "WINDOW_CLEAR");

        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("totalRuns", allEvents.size());
        counts.put("peakConcurrency", peakConcurrency);
        counts.put("peakWeight", peakWeight);
        counts.put("exactCollisions", exactCollisions);
        counts.put("nearMisses", nearMisses);
        counts.put("uniqueIncidents", findings.size());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fleetName", fleetName);
        result.put("verdict", verdict);
        result.put("windowStartUtc", ISO_UTC.format(windowStartUtc));
        result.put("horizonHours", safeHorizon);
        result.put("overlapWindowMin", safeOverlap);
        result.put("counts", counts);
        result.put("peakMomentUtc", ISO_UTC.format(peakMomentUtc));
        result.put("peakMomentLabel", SHORT_UTC.format(peakMomentUtc) + " (" + SHORT_MYT.format(peakMomentUtc) + ")");
        result.put("peakJobs", peakJobNames);
        result.put("hourlyRuns", hourlyRuns);
        result.put("hourlyPeakConcurrency", hourlyPeakConcurrency);
        result.put("hourlyPeakWeight", hourlyPeakWeight);
        result.put("findings", findings);
        result.put("jobSummaries", jobSummaries);
        result.put("staggeredJobs", staggeredFleet.stream().map(JobSpec::toMap).toList());
        result.put("springExport", renderSpringExport(staggeredFleet));
        result.put("k8sExport", renderK8sExport(staggeredFleet));
        result.put("validationErrors", validationErrors);
        return result;
    }

    private static String buildImpactText(
            String severity, List<String> names, Set<String> pools, List<String> zones, int weight) {
        String poolLabel = String.join(", ", pools);
        String crossTz = zones.size() > 1 ? " across " + zones.size() + " timezones (" + String.join(" vs ", zones) + ")" : "";
        return switch (severity) {
            case "storm" -> names.size() + " jobs fire simultaneously" + crossTz + " targeting "
                    + poolLabel + " (combined load score " + weight + "). High risk of DB pool exhaustion or lock timeouts.";
            case "collision" -> names.size() + " jobs collide on the exact same minute" + crossTz + " hitting "
                    + poolLabel + " (load score " + weight + ").";
            default -> "Execution windows overlap within the guard buffer" + crossTz + " on "
                    + poolLabel + " (load score " + weight + ").";
        };
    }

    public List<JobSpec> computeStaggeredFleet(List<JobSpec> jobs) {
        int[] primeOffsets = {0, 7, 17, 29, 41, 53, 11, 23, 37, 47};
        List<JobSpec> out = new ArrayList<>();
        int idx = 0;
        for (JobSpec job : jobs) {
            if (!job.enabled()) {
                out.add(job);
                continue;
            }
            try {
                String staggeredCron = CronExpression.parse(job.cron()).withMinuteOffset(primeOffsets[idx % primeOffsets.length]);
                out.add(new JobSpec(job.id(), job.name(), staggeredCron, job.timezone(),
                        job.durationMin(), job.weight(), job.resourcePool(), job.enabled()));
                idx++;
            } catch (Exception ignored) {
                out.add(job);
            }
        }
        return out;
    }

    private static String renderSpringExport(List<JobSpec> jobs) {
        StringBuilder sb = new StringBuilder();
        sb.append("// Recommended staggered Spring @Scheduled configuration\n");
        sb.append("@Component\npublic class StaggeredBatchScheduler {\n\n");
        for (JobSpec j : jobs) {
            if (!j.enabled()) continue;
            sb.append("    @Scheduled(cron = \"").append(CronExpression.parse(j.cron()).toSpringCron())
                    .append("\", zone = \"").append(j.timezone()).append("\")\n");
            sb.append("    public void ").append(toCamelCase(j.name())).append("() {\n");
            sb.append("        // Pool: ").append(j.resourcePool())
                    .append(" | Est. duration: ").append(j.durationMin()).append("m\n    }\n\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static String renderK8sExport(List<JobSpec> jobs) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Recommended staggered Kubernetes CronJob manifests\n");
        for (JobSpec j : jobs) {
            if (!j.enabled()) continue;
            String slug = j.id().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]+", "-");
            sb.append("---\napiVersion: batch/v1\nkind: CronJob\nmetadata:\n  name: ").append(slug).append("\n");
            sb.append("spec:\n  schedule: \"").append(CronExpression.parse(j.cron()).toUnixCron()).append("\"\n");
            sb.append("  timeZone: \"").append(j.timezone()).append("\"\n  concurrencyPolicy: Forbid\n");
        }
        return sb.toString();
    }

    private static String toCamelCase(String name) {
        String[] parts = name.replaceAll("[^A-Za-z0-9]+", " ").trim().split("\\s+");
        StringBuilder sb = new StringBuilder("run");
        for (String p : parts) {
            if (p.isEmpty()) continue;
            sb.append(Character.toUpperCase(p.charAt(0)));
            if (p.length() > 1) sb.append(p.substring(1).toLowerCase(Locale.ROOT));
        }
        return sb.toString();
    }
}
