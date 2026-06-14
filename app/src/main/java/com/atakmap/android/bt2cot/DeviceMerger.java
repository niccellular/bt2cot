
package com.atakmap.android.bt2cot;

import java.util.ArrayList;
import java.util.List;

/**
 * Collapses the per-identity tracks produced at ingest into one cluster per
 * physical device. Deterministic groups (beacons, stable MACs) pass through
 * untouched; when {@link Options#heuristicMerge} is set, rotating BLE private
 * addresses are linked by two heuristics:
 *
 * <ul>
 *   <li><b>Tier 2 (fingerprint):</b> two rotating tracks with the same
 *       advertising fingerprint that never overlap in time and are spatially
 *       close. Temporal exclusivity is the key discriminator between "one device
 *       rotating its MAC" (sequential) and "two identical devices present at
 *       once" (overlapping) &mdash; the latter is left unmerged.</li>
 *   <li><b>Tier 3 (handoff):</b> two rotating tracks where the later one starts
 *       within {@code maxGapMs} of the earlier one ending, at nearly the same
 *       place, with continuous boundary RSSI &mdash; even if fingerprints differ
 *       (e.g. a phone that changes the advertised payload as it rotates).</li>
 * </ul>
 *
 * <p>Android-free so it can be unit-tested on a plain JVM.
 */
public final class DeviceMerger {

    private static final double M_PER_DEG_LAT = 111_320.0;

    /** Tunables for the heuristic linking tiers. */
    public static final class Options {
        public final boolean heuristicMerge;
        public final long maxGapMs;
        public final double maxLinkMeters;
        public final int maxRssiJumpDb;

        public Options(boolean heuristicMerge, long maxGapMs,
                double maxLinkMeters, int maxRssiJumpDb) {
            this.heuristicMerge = heuristicMerge;
            this.maxGapMs = maxGapMs;
            this.maxLinkMeters = maxLinkMeters;
            this.maxRssiJumpDb = maxRssiJumpDb;
        }

        /** Reasonable defaults: 5 min rotation gap, 60 m, 12 dB. */
        public static Options defaults(boolean heuristicMerge) {
            return new Options(heuristicMerge, 5 * 60_000L, 60.0, 12);
        }
    }

    /** One per-identity group as collected at ingest. Immutable. */
    public static final class Track {
        public final String identityKey;
        public final String fingerprint;
        public final boolean rotating;
        public final long firstSeen;
        public final long lastSeen;
        public final int firstRssi; // rssi of the chronologically first sample
        public final int lastRssi;  // rssi of the chronologically last sample
        public final double repLat;
        public final double repLng;
        public final List<Sample> samples;

        private Track(String identityKey, String fingerprint, boolean rotating,
                long firstSeen, long lastSeen, int firstRssi, int lastRssi,
                double repLat, double repLng, List<Sample> samples) {
            this.identityKey = identityKey;
            this.fingerprint = fingerprint;
            this.rotating = rotating;
            this.firstSeen = firstSeen;
            this.lastSeen = lastSeen;
            this.firstRssi = firstRssi;
            this.lastRssi = lastRssi;
            this.repLat = repLat;
            this.repLng = repLng;
            this.samples = samples;
        }

        /** Derive a track's summary stats from its samples. */
        public static Track of(String identityKey, List<Sample> samples) {
            long first = Long.MAX_VALUE, last = Long.MIN_VALUE;
            int firstRssi = 0, lastRssi = 0;
            double sumLat = 0, sumLng = 0;
            for (Sample s : samples) {
                if (s.time <= first) {
                    first = s.time;
                    firstRssi = s.rssi;
                }
                if (s.time >= last) {
                    last = s.time;
                    lastRssi = s.rssi;
                }
                sumLat += s.lat;
                sumLng += s.lng;
            }
            int n = samples.size();
            Sample meta = samples.get(0);
            return new Track(identityKey, meta.fingerprint, meta.rotating,
                    first, last, firstRssi, lastRssi,
                    sumLat / n, sumLng / n, samples);
        }
    }

    /** A merged physical device. */
    public static final class Cluster {
        public final String key;
        public final List<Sample> samples;
        /** How many ingest tracks were merged into this cluster. */
        public final int trackCount;

        Cluster(String key, List<Sample> samples, int trackCount) {
            this.key = key;
            this.samples = samples;
            this.trackCount = trackCount;
        }
    }

    private DeviceMerger() {
    }

    public static List<Cluster> cluster(List<Track> tracks, Options opt) {
        final int n = tracks.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++)
            parent[i] = i;

        if (opt.heuristicMerge) {
            for (int i = 0; i < n; i++) {
                Track a = tracks.get(i);
                if (!isLinkable(a))
                    continue;
                for (int j = i + 1; j < n; j++) {
                    Track b = tracks.get(j);
                    if (!isLinkable(b))
                        continue;
                    if (shouldLink(a, b, opt))
                        union(parent, i, j);
                }
            }
        }

        // Gather members by union-find root, preserving input order.
        List<List<Integer>> groups = new ArrayList<>();
        int[] groupOf = new int[n];
        for (int i = 0; i < n; i++)
            groupOf[i] = -1;
        for (int i = 0; i < n; i++) {
            int root = find(parent, i);
            if (groupOf[root] == -1) {
                groupOf[root] = groups.size();
                groups.add(new ArrayList<>());
            }
            groups.get(groupOf[root]).add(i);
        }

        List<Cluster> out = new ArrayList<>();
        for (List<Integer> members : groups) {
            List<Sample> merged = new ArrayList<>();
            String beaconKey = null;        // first beacon identity seen, if any
            String earliestMacKey = null;   // earliest-seen MAC key as fallback
            long earliest = Long.MAX_VALUE;
            for (int idx : members) {
                Track t = tracks.get(idx);
                merged.addAll(t.samples);
                if (!t.identityKey.startsWith("mac:")) {
                    if (beaconKey == null)
                        beaconKey = t.identityKey;
                } else if (t.firstSeen < earliest) {
                    earliest = t.firstSeen;
                    earliestMacKey = t.identityKey;
                }
            }
            String key = (beaconKey != null) ? beaconKey : earliestMacKey;
            out.add(new Cluster(key, merged, members.size()));
        }
        return out;
    }

    /**
     * Only rotating, not-yet-identified addresses may be heuristically linked. A
     * track with a beacon identity is already pinned to a physical device and must
     * never be folded into another (two distinct beacons can share a fingerprint).
     */
    private static boolean isLinkable(Track t) {
        return t.rotating && t.identityKey.startsWith("mac:");
    }

    private static boolean shouldLink(Track a, Track b, Options opt) {
        if (overlapInTime(a, b))
            return false; // same device's addresses are sequential, not concurrent
        double dist = metres(a.repLat, a.repLng, b.repLat, b.repLng);
        if (dist > opt.maxLinkMeters)
            return false;

        // Tier 2: identical, non-empty fingerprint is strong evidence on its own.
        if (a.fingerprint != null && !a.fingerprint.isEmpty()
                && a.fingerprint.equals(b.fingerprint))
            return true;

        // Tier 3: temporal handoff with continuous RSSI, fingerprint-agnostic.
        Track earlier = (a.lastSeen <= b.lastSeen) ? a : b;
        Track later = (earlier == a) ? b : a;
        long gap = later.firstSeen - earlier.lastSeen;
        if (gap < 0 || gap > opt.maxGapMs)
            return false;
        int rssiJump = Math.abs(later.firstRssi - earlier.lastRssi);
        return rssiJump <= opt.maxRssiJumpDb;
    }

    private static boolean overlapInTime(Track a, Track b) {
        return a.firstSeen <= b.lastSeen && b.firstSeen <= a.lastSeen;
    }

    /** Local-tangent-plane distance in metres; fine for the short links we gate on. */
    private static double metres(double lat1, double lng1, double lat2, double lng2) {
        double mPerDegLng = M_PER_DEG_LAT * Math.cos(Math.toRadians(lat1));
        double dx = (lng2 - lng1) * mPerDegLng;
        double dy = (lat2 - lat1) * M_PER_DEG_LAT;
        return Math.hypot(dx, dy);
    }

    /**************************** UNION-FIND *****************************/

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static void union(int[] parent, int i, int j) {
        int ri = find(parent, i), rj = find(parent, j);
        if (ri != rj)
            parent[ri] = rj;
    }
}
