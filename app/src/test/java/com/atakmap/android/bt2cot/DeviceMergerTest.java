
package com.atakmap.android.bt2cot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Unit tests for the clustering / de-dup pass in {@link DeviceMerger}. */
public class DeviceMergerTest {

    private static final double LAT = 35.0, LNG = -120.0;

    /** A rotating-RPA track of two samples at one place over [t0,t1]. */
    private static DeviceMerger.Track track(String key, String fp, boolean rotating,
            double lat, double lng, long t0, long t1, int rssi0, int rssi1) {
        List<Sample> s = new ArrayList<>();
        s.add(new Sample(rssi0, lat, lng, Double.NaN, "addr", "", "BLE",
                Integer.MIN_VALUE, key, fp, rotating, t0));
        s.add(new Sample(rssi1, lat, lng, Double.NaN, "addr", "", "BLE",
                Integer.MIN_VALUE, key, fp, rotating, t1));
        return DeviceMerger.Track.of(key, s);
    }

    private static int clusterCount(List<DeviceMerger.Track> tracks, boolean merge) {
        return DeviceMerger.cluster(tracks, DeviceMerger.Options.defaults(merge)).size();
    }

    @Test
    public void deterministicPassthroughWhenToggleOff() {
        List<DeviceMerger.Track> tracks = Arrays.asList(
                track("mac:A", "F", true, LAT, LNG, 0, 1000, -70, -70),
                track("mac:B", "F", true, LAT, LNG, 2000, 3000, -70, -70));
        assertEquals(2, clusterCount(tracks, false));
    }

    @Test
    public void mergesSameFingerprintSequentialNearby() {
        List<DeviceMerger.Track> tracks = Arrays.asList(
                track("mac:A", "F", true, LAT, LNG, 0, 1000, -70, -70),
                track("mac:B", "F", true, LAT, LNG, 2000, 3000, -70, -70));
        assertEquals(1, clusterCount(tracks, true));
    }

    @Test
    public void doesNotMergeOverlappingInTime() {
        // Same fingerprint but present at the same time -> two distinct devices.
        List<DeviceMerger.Track> tracks = Arrays.asList(
                track("mac:A", "F", true, LAT, LNG, 0, 3000, -70, -70),
                track("mac:B", "F", true, LAT, LNG, 1000, 2000, -70, -70));
        assertEquals(2, clusterCount(tracks, true));
    }

    @Test
    public void doesNotMergeWhenFarApart() {
        // ~2.2 km apart -> beyond the spatial gate.
        List<DeviceMerger.Track> tracks = Arrays.asList(
                track("mac:A", "F", true, LAT, LNG, 0, 1000, -70, -70),
                track("mac:B", "F", true, LAT + 0.02, LNG, 2000, 3000, -70, -70));
        assertEquals(2, clusterCount(tracks, true));
    }

    @Test
    public void tier3LinksHandoffAcrossDifferentFingerprints() {
        // Different fingerprints, but a clean temporal handoff with steady RSSI.
        List<DeviceMerger.Track> tracks = Arrays.asList(
                track("mac:A", "F1", true, LAT, LNG, 0, 1000, -71, -70),
                track("mac:B", "F2", true, LAT, LNG, 1500, 2500, -72, -71));
        assertEquals(1, clusterCount(tracks, true));
    }

    @Test
    public void tier3RejectsRssiDiscontinuity() {
        // Same timing/place but the boundary RSSI jumps 30 dB -> not a handoff.
        List<DeviceMerger.Track> tracks = Arrays.asList(
                track("mac:A", "F1", true, LAT, LNG, 0, 1000, -71, -40),
                track("mac:B", "F2", true, LAT, LNG, 1500, 2500, -72, -71));
        assertEquals(2, clusterCount(tracks, true));
    }

    @Test
    public void beaconsAreNeverHeuristicallyMerged() {
        // Two distinct beacons that happen to share a fingerprint and timing.
        List<DeviceMerger.Track> tracks = Arrays.asList(
                track("ibeacon:one", "F", true, LAT, LNG, 0, 1000, -70, -70),
                track("ibeacon:two", "F", true, LAT, LNG, 2000, 3000, -70, -70));
        List<DeviceMerger.Cluster> c = DeviceMerger.cluster(tracks,
                DeviceMerger.Options.defaults(true));
        assertEquals(2, c.size());
    }

    @Test
    public void clusterKeyPrefersBeaconAndCountsTracks() {
        List<DeviceMerger.Track> tracks = Arrays.asList(
                track("mac:A", "F", true, LAT, LNG, 0, 1000, -70, -70),
                track("mac:B", "F", true, LAT, LNG, 2000, 3000, -70, -70));
        List<DeviceMerger.Cluster> c = DeviceMerger.cluster(tracks,
                DeviceMerger.Options.defaults(true));
        assertEquals(1, c.size());
        assertEquals(2, c.get(0).trackCount);
        assertEquals(4, c.get(0).samples.size());
        assertTrue(c.get(0).key.startsWith("mac:"));
    }
}
