
package com.atakmap.android.bt2cot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure (Android-free) helpers for turning a BLE advertisement into a stable
 * identity, so the rotating private addresses of one physical device can be
 * collapsed back together.
 *
 * <p>Three signals, in decreasing confidence:
 * <ol>
 *   <li><b>Beacon identity</b> &mdash; iBeacon / Eddystone-UID / AltBeacon carry a
 *       protocol-defined stable id in their payload that survives MAC rotation.</li>
 *   <li><b>Stable address</b> &mdash; public and static-random addresses do not
 *       rotate, so the MAC itself is a stable key.</li>
 *   <li><b>Fingerprint</b> &mdash; for rotating addresses with no beacon id, the
 *       shape of the advertisement (service UUIDs + manufacturer ids + name + tx
 *       power) is a best-effort link, resolved later by {@link DeviceMerger}.</li>
 * </ol>
 *
 * <p>Kept free of Android types (operates on {@code byte[]}, {@code Map},
 * {@code List<String>}) so it can be unit-tested on a plain JVM.
 */
public final class DeviceIdentity {

    /** Company identifier for Apple, whose manufacturer data carries iBeacon. */
    private static final int APPLE_COMPANY_ID = 0x004C;
    /** 16-bit service UUID used by Eddystone, as a lowercase 128-bit string. */
    private static final String EDDYSTONE_UUID = "0000feaa-0000-1000-8000-00805f9b34fb";

    /** Returned by {@link #isRotatingAddress} callers when the type is unknown. */
    public static final int ADDRESS_TYPE_UNKNOWN = -1;
    /** Mirrors {@code BluetoothDevice.ADDRESS_TYPE_RANDOM} (API 35+). */
    public static final int ADDRESS_TYPE_RANDOM = 1;
    /** Mirrors {@code BluetoothDevice.ADDRESS_TYPE_PUBLIC} (API 35+). */
    public static final int ADDRESS_TYPE_PUBLIC = 0;

    private DeviceIdentity() {
    }

    /**
     * Parse a recognised beacon identity from the advertisement, or {@code null}.
     *
     * @param manufacturerData company id -&gt; manufacturer-specific bytes
     * @param serviceData       128-bit service UUID (lowercase) -&gt; service bytes
     */
    public static String beaconId(Map<Integer, byte[]> manufacturerData,
            Map<String, byte[]> serviceData) {
        if (manufacturerData != null) {
            byte[] apple = manufacturerData.get(APPLE_COMPANY_ID);
            String ib = parseIBeacon(apple);
            if (ib != null)
                return ib;
            // AltBeacon lives in manufacturer data under the vendor's own company
            // id; scan every block for the 0xBEAC code at offset 2.
            for (byte[] data : manufacturerData.values()) {
                String ab = parseAltBeacon(data);
                if (ab != null)
                    return ab;
            }
        }
        if (serviceData != null) {
            byte[] eddy = serviceData.get(EDDYSTONE_UUID);
            String es = parseEddystoneUid(eddy);
            if (es != null)
                return es;
        }
        return null;
    }

    /** iBeacon: [0x02,0x15, uuid(16), major(2), minor(2), txpower(1)]. */
    private static String parseIBeacon(byte[] d) {
        if (d == null || d.length < 23)
            return null;
        if ((d[0] & 0xFF) != 0x02 || (d[1] & 0xFF) != 0x15)
            return null;
        String uuid = hex(d, 2, 16);
        int major = ((d[18] & 0xFF) << 8) | (d[19] & 0xFF);
        int minor = ((d[20] & 0xFF) << 8) | (d[21] & 0xFF);
        return String.format(Locale.US, "ibeacon:%s-%d-%d", uuid, major, minor);
    }

    /** AltBeacon: [beaconCode(2)=0xBEAC, beaconId(20), refRssi(1), mfgRsvd(1)]. */
    private static String parseAltBeacon(byte[] d) {
        if (d == null || d.length < 22)
            return null;
        if ((d[0] & 0xFF) != 0xBE || (d[1] & 0xFF) != 0xAC)
            return null;
        return "altbeacon:" + hex(d, 2, 20);
    }

    /** Eddystone-UID: [frame(1)=0x00, txpower(1), namespace(10), instance(6), rfu(2)]. */
    private static String parseEddystoneUid(byte[] d) {
        if (d == null || d.length < 18)
            return null;
        if ((d[0] & 0xFF) != 0x00) // 0x00 = UID frame
            return null;
        String ns = hex(d, 2, 10);
        String inst = hex(d, 12, 6);
        return "eddystone:" + ns + "-" + inst;
    }

    /**
     * Whether a BLE address rotates (and so cannot be a stable key by itself).
     *
     * <p>Prefers the OS-reported address type when the caller has it (API 35+);
     * otherwise infers from the two most-significant bits of the first octet of a
     * random address: {@code 01} = resolvable private, {@code 00} = non-resolvable
     * private (both rotate); {@code 11} = static random (stable). A public address
     * is stable. When the type is unknown we cannot tell public from random, so we
     * use the bit heuristic and err toward <em>stable</em> (never a false merge).
     *
     * @param mac         hardware address, e.g. {@code "AA:BB:CC:DD:EE:FF"}
     * @param addressType {@link #ADDRESS_TYPE_PUBLIC}/{@link #ADDRESS_TYPE_RANDOM}
     *                    or {@link #ADDRESS_TYPE_UNKNOWN}
     */
    public static boolean isRotatingAddress(String mac, int addressType) {
        if (addressType == ADDRESS_TYPE_PUBLIC)
            return false;
        if (mac == null || mac.length() < 2)
            return false;
        int first;
        try {
            first = Integer.parseInt(mac.substring(0, 2), 16);
        } catch (NumberFormatException e) {
            return false;
        }
        int topTwo = (first & 0xC0) >> 6;
        if (addressType == ADDRESS_TYPE_RANDOM)
            // Definitely random: only static-random (0b11) is stable.
            return topTwo != 0b11;
        // Type unknown: treat resolvable/non-resolvable private bit patterns as
        // rotating, everything else (incl. ambiguous public) as stable.
        return topTwo == 0b01 || topTwo == 0b00;
    }

    /**
     * Order-independent fingerprint of an advertisement's stable-ish shape. Two
     * readings from the same physical device (even under different MACs) should
     * produce the same string.
     */
    public static String fingerprint(List<String> serviceUuids,
            Set<Integer> manufacturerIds, String name, int txPower) {
        TreeSet<String> uuids = new TreeSet<>();
        if (serviceUuids != null)
            for (String u : serviceUuids)
                if (u != null)
                    uuids.add(u.toLowerCase(Locale.US));

        TreeSet<Integer> mfg = new TreeSet<>();
        if (manufacturerIds != null)
            mfg.addAll(manufacturerIds);

        List<String> mfgHex = new ArrayList<>();
        for (int id : mfg)
            mfgHex.add(String.format(Locale.US, "%04x", id & 0xFFFF));

        String n = (name == null) ? "" : name.trim();
        return "u=" + String.join(",", uuids)
                + "|m=" + String.join(",", mfgHex)
                + "|n=" + n
                + "|t=" + txPower;
    }

    /**
     * Deterministic grouping key: the beacon id when present, otherwise the MAC.
     * Rotating MACs still get a per-address key here (merged later); they are
     * flagged via {@code rotating} so {@link DeviceMerger} knows it may link them.
     */
    public static String identityKey(String beaconId, String mac) {
        if (beaconId != null)
            return beaconId;
        return "mac:" + mac;
    }

    /** Big-endian hex of {@code len} bytes from {@code off}. */
    private static String hex(byte[] d, int off, int len) {
        StringBuilder sb = new StringBuilder(len * 2);
        for (int i = 0; i < len; i++)
            sb.append(String.format(Locale.US, "%02x", d[off + i] & 0xFF));
        return sb.toString();
    }

    // Kept for symmetry / potential callers; not currently used internally.
    static List<String> sortedLower(List<String> in) {
        List<String> out = new ArrayList<>();
        if (in != null)
            for (String s : in)
                if (s != null)
                    out.add(s.toLowerCase(Locale.US));
        Collections.sort(out);
        return out;
    }
}
