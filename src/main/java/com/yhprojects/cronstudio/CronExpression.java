package com.yhprojects.cronstudio;

import java.time.*;
import java.util.*;

/**
 * Standard 5-field Unix cron and 6-field Spring @Scheduled cron expression parser
 * with timezone- and DST-aware firing instant enumeration.
 */
public final class CronExpression {

    private final String raw;
    private final boolean sixField;
    private final BitSet seconds;
    private final BitSet minutes;
    private final BitSet hours;
    private final BitSet daysOfMonth;
    private final BitSet months;
    private final BitSet daysOfWeek;
    private final boolean domWildcard;
    private final boolean dowWildcard;

    private static final Map<String, Integer> MONTH_NAMES = Map.ofEntries(
            Map.entry("JAN", 1), Map.entry("FEB", 2), Map.entry("MAR", 3),
            Map.entry("APR", 4), Map.entry("MAY", 5), Map.entry("JUN", 6),
            Map.entry("JUL", 7), Map.entry("AUG", 8), Map.entry("SEP", 9),
            Map.entry("OCT", 10), Map.entry("NOV", 11), Map.entry("DEC", 12)
    );

    private static final Map<String, Integer> DOW_NAMES = Map.ofEntries(
            Map.entry("SUN", 0), Map.entry("MON", 1), Map.entry("TUE", 2),
            Map.entry("WED", 3), Map.entry("THU", 4), Map.entry("FRI", 5),
            Map.entry("SAT", 6)
    );

    private CronExpression(
            String raw, boolean sixField,
            BitSet seconds, BitSet minutes, BitSet hours,
            BitSet daysOfMonth, BitSet months, BitSet daysOfWeek,
            boolean domWildcard, boolean dowWildcard) {
        this.raw = raw;
        this.sixField = sixField;
        this.seconds = seconds;
        this.minutes = minutes;
        this.hours = hours;
        this.daysOfMonth = daysOfMonth;
        this.months = months;
        this.daysOfWeek = daysOfWeek;
        this.domWildcard = domWildcard;
        this.dowWildcard = dowWildcard;
    }

    public static CronExpression parse(String expr) {
        if (expr == null || expr.isBlank()) {
            throw new IllegalArgumentException("Cron expression cannot be empty");
        }
        String normalized = expr.trim().replaceAll("\\s+", " ");
        normalized = switch (normalized.toLowerCase(Locale.ROOT)) {
            case "@hourly" -> "0 * * * *";
            case "@daily", "@midnight" -> "0 0 * * *";
            case "@weekly" -> "0 0 * * 0";
            case "@monthly" -> "0 0 1 * *";
            default -> normalized;
        };

        String[] parts = normalized.split(" ");
        if (parts.length != 5 && parts.length != 6) {
            throw new IllegalArgumentException(
                    "Cron expression must have 5 (Unix) or 6 (Spring) fields, got " + parts.length + ": " + expr);
        }

        boolean sixField = parts.length == 6;
        int offset = sixField ? 1 : 0;

        BitSet sec = sixField ? parseField(parts[0], 0, 59, null) : singleBit(0);
        BitSet min = parseField(parts[offset], 0, 59, null);
        BitSet hr = parseField(parts[offset + 1], 0, 23, null);
        String domToken = parts[offset + 2];
        String dowToken = parts[offset + 4];
        boolean domWild = domToken.equals("*") || domToken.equals("?");
        boolean dowWild = dowToken.equals("*") || dowToken.equals("?");
        BitSet dom = parseField(domToken.equals("?") ? "*" : domToken, 1, 31, null);
        BitSet mon = parseField(parts[offset + 3], 1, 12, MONTH_NAMES);
        BitSet dow = parseField(dowToken.equals("?") ? "*" : dowToken, 0, 7, DOW_NAMES);
        if (dow.get(7)) {
            dow.set(0);
            dow.clear(7);
        }

        return new CronExpression(expr.trim(), sixField, sec, min, hr, dom, mon, dow, domWild, dowWild);
    }

    private static BitSet singleBit(int v) {
        BitSet bs = new BitSet();
        bs.set(v);
        return bs;
    }

    private static BitSet parseField(String token, int min, int max, Map<String, Integer> aliases) {
        BitSet result = new BitSet(max + 1);
        for (String segment : token.split(",")) {
            String part = segment.trim().toUpperCase(Locale.ROOT);
            if (part.isEmpty()) {
                throw new IllegalArgumentException("Empty cron field segment in: " + token);
            }
            int step = 1;
            int slashIdx = part.indexOf('/');
            if (slashIdx >= 0) {
                step = Integer.parseInt(part.substring(slashIdx + 1));
                if (step <= 0) throw new IllegalArgumentException("Step must be > 0 in: " + token);
                part = part.substring(0, slashIdx);
            }
            int start;
            int end;
            if (part.equals("*") || part.isEmpty()) {
                start = min;
                end = max;
            } else if (part.contains("-")) {
                String[] bounds = part.split("-", 2);
                start = parseAtom(bounds[0], min, max, aliases);
                end = parseAtom(bounds[1], min, max, aliases);
                if (start > end) {
                    throw new IllegalArgumentException("Invalid range " + part + " in: " + token);
                }
            } else {
                start = parseAtom(part, min, max, aliases);
                end = slashIdx >= 0 ? max : start;
            }
            for (int v = start; v <= end; v += step) {
                result.set(v);
            }
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("Cron field matches no values: " + token);
        }
        return result;
    }

    private static int parseAtom(String atom, int min, int max, Map<String, Integer> aliases) {
        if (aliases != null && aliases.containsKey(atom)) {
            return aliases.get(atom);
        }
        int v = Integer.parseInt(atom);
        if (v < min || v > max) {
            throw new IllegalArgumentException("Cron value " + v + " out of bounds [" + min + "," + max + "]");
        }
        return v;
    }

    public boolean matches(ZonedDateTime zdt) {
        if (!months.get(zdt.getMonthValue())) return false;
        int dowVal = zdt.getDayOfWeek().getValue() % 7;
        boolean domMatch = daysOfMonth.get(zdt.getDayOfMonth());
        boolean dowMatch = daysOfWeek.get(dowVal);
        boolean dayOk;
        if (domWildcard && dowWildcard) dayOk = true;
        else if (domWildcard) dayOk = dowMatch;
        else if (dowWildcard) dayOk = domMatch;
        else dayOk = domMatch || dowMatch;
        if (!dayOk) return false;
        if (!hours.get(zdt.getHour())) return false;
        if (!minutes.get(zdt.getMinute())) return false;
        return seconds.get(zdt.getSecond());
    }

    public List<Instant> enumerateInstants(Instant startUtc, Instant endUtc, ZoneId zone, int maxRuns) {
        List<Instant> hits = new ArrayList<>();
        long startEpochMin = (startUtc.getEpochSecond() + 59) / 60;
        long endEpochMin = endUtc.getEpochSecond() / 60;
        int firstSec = Math.max(0, seconds.nextSetBit(0));

        for (long m = startEpochMin; m < endEpochMin && hits.size() < maxRuns; m++) {
            Instant candidate = Instant.ofEpochSecond(m * 60L + firstSec);
            ZonedDateTime local = candidate.atZone(zone);
            if (matches(local)) {
                hits.add(candidate);
            }
        }
        return hits;
    }

    public String withMinuteOffset(int minuteOffset) {
        int shift = Math.floorMod(minuteOffset, 60);
        if (shift == 0) return raw;
        String[] parts = raw.trim().replaceAll("\\s+", " ").split(" ");
        if (parts.length != 5 && parts.length != 6) return raw;
        int minIdx = parts.length == 6 ? 1 : 0;
        String minField = parts[minIdx];

        if (minField.matches("\\d+")) {
            int val = (Integer.parseInt(minField) + shift) % 60;
            parts[minIdx] = String.valueOf(val);
        } else if (minField.startsWith("*/")) {
            int step = Integer.parseInt(minField.substring(2));
            int start = shift % step;
            parts[minIdx] = start == 0 ? minField : (start + "-59/" + step);
        } else if (minField.equals("*")) {
            return raw;
        } else {
            String[] segs = minField.split(",");
            List<String> shifted = new ArrayList<>();
            boolean allNumeric = true;
            for (String seg : segs) {
                if (seg.trim().matches("\\d+")) {
                    shifted.add(String.valueOf((Integer.parseInt(seg.trim()) + shift) % 60));
                } else {
                    allNumeric = false;
                    break;
                }
            }
            if (allNumeric) {
                parts[minIdx] = String.join(",", shifted);
            }
        }
        return String.join(" ", parts);
    }

    public String toSpringCron() {
        String[] parts = raw.trim().replaceAll("\\s+", " ").split(" ");
        if (parts.length == 6) return String.join(" ", parts);
        if (parts.length == 5) return "0 " + String.join(" ", parts);
        return raw;
    }

    public String toUnixCron() {
        String[] parts = raw.trim().replaceAll("\\s+", " ").split(" ");
        if (parts.length == 5) return String.join(" ", parts);
        if (parts.length == 6) return String.join(" ", Arrays.copyOfRange(parts, 1, 6));
        return raw;
    }

    public boolean isSixField() { return sixField; }
    public String raw() { return raw; }
}
