
package com.atakmap.android.bt2cot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Unit tests for the Android-free identity parsing in {@link DeviceIdentity}. */
public class DeviceIdentityTest {

    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++)
            b[i] = (byte) v[i];
        return b;
    }

    @Test
    public void parsesIBeacon() {
        // 0x02 0x15, 16-byte UUID (all 0x11), major=1, minor=2, txpower=-59
        byte[] d = bytes(0x02, 0x15,
                0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x11,
                0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x11,
                0x00, 0x01, 0x00, 0x02, 0xC5);
        Map<Integer, byte[]> mfg = new HashMap<>();
        mfg.put(0x004C, d);
        String id = DeviceIdentity.beaconId(mfg, null);
        assertEquals("ibeacon:11111111111111111111111111111111-1-2", id);
    }

    @Test
    public void parsesEddystoneUid() {
        // frame 0x00, txpower, 10-byte namespace, 6-byte instance, 2 rfu
        byte[] d = bytes(0x00, 0xEE,
                0xAA, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA,
                0xBB, 0xBB, 0xBB, 0xBB, 0xBB, 0xBB,
                0x00, 0x00);
        Map<String, byte[]> svc = new HashMap<>();
        svc.put("0000feaa-0000-1000-8000-00805f9b34fb", d);
        String id = DeviceIdentity.beaconId(null, svc);
        assertEquals("eddystone:aaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbb", id);
    }

    @Test
    public void noBeaconReturnsNull() {
        Map<Integer, byte[]> mfg = new HashMap<>();
        mfg.put(0x00E0, bytes(0x01, 0x02, 0x03));
        assertNull(DeviceIdentity.beaconId(mfg, null));
        assertNull(DeviceIdentity.beaconId(null, null));
    }

    @Test
    public void rotatingAddressClassification() {
        // Top two bits 01 -> resolvable private -> rotating. 0x40 = 0b01000000.
        assertTrue(DeviceIdentity.isRotatingAddress("40:11:22:33:44:55",
                DeviceIdentity.ADDRESS_TYPE_UNKNOWN));
        // Top two bits 00 -> non-resolvable private -> rotating. 0x10 = 0b00010000.
        assertTrue(DeviceIdentity.isRotatingAddress("10:11:22:33:44:55",
                DeviceIdentity.ADDRESS_TYPE_UNKNOWN));
        // Top two bits 11 -> static random -> stable. 0xC0 = 0b11000000.
        assertFalse(DeviceIdentity.isRotatingAddress("C0:11:22:33:44:55",
                DeviceIdentity.ADDRESS_TYPE_UNKNOWN));
        // Explicit public -> always stable regardless of bits.
        assertFalse(DeviceIdentity.isRotatingAddress("40:11:22:33:44:55",
                DeviceIdentity.ADDRESS_TYPE_PUBLIC));
    }

    @Test
    public void fingerprintIsOrderIndependent() {
        List<String> u1 = Arrays.asList("0000180f-0000-1000-8000-00805f9b34fb",
                "0000180a-0000-1000-8000-00805f9b34fb");
        List<String> u2 = new ArrayList<>(u1);
        java.util.Collections.reverse(u2);
        Set<Integer> m1 = new HashSet<>(Arrays.asList(0x004C, 0x00E0));
        Set<Integer> m2 = new HashSet<>(Arrays.asList(0x00E0, 0x004C));
        String fp1 = DeviceIdentity.fingerprint(u1, m1, "Tag", -59);
        String fp2 = DeviceIdentity.fingerprint(u2, m2, "Tag", -59);
        assertEquals(fp1, fp2);
    }

    @Test
    public void identityKeyPrefersBeacon() {
        assertEquals("ibeacon:x", DeviceIdentity.identityKey("ibeacon:x", "AA:BB"));
        assertEquals("mac:AA:BB", DeviceIdentity.identityKey(null, "AA:BB"));
    }
}
