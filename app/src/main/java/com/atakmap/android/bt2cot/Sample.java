
package com.atakmap.android.bt2cot;

/**
 * A single Bluetooth observation: the signal seen from a device together with
 * the observer's own position at the moment of the reading.
 *
 * <p>RSSI is stored as the <em>raw</em> value in dBm (a negative number such as
 * -75). Keeping the raw dBm lets the estimator convert to range (path-loss) and
 * to linear power (weighting) correctly.
 *
 * <p>Bluetooth (both BLE advertising and Classic inquiry) lives in the 2.4 GHz
 * ISM band, so &mdash; unlike Wi-Fi &mdash; there is no per-reading frequency to
 * record; the estimator always uses the 2.4 GHz path-loss exponent.
 */
public final class Sample {

    /** Raw received signal strength, dBm (negative; closer to 0 is stronger). */
    public final int rssi;
    /** Observer latitude at the time of the reading, decimal degrees. */
    public final double lat;
    /** Observer longitude at the time of the reading, decimal degrees. */
    public final double lng;
    /** Observer altitude, metres HAE, or {@link Double#NaN} if unknown. */
    public final double alt;
    /** Device hardware address (MAC), e.g. {@code "AA:BB:CC:DD:EE:FF"}. */
    public final String address;
    /** Device name if advertised, otherwise empty. */
    public final String name;
    /** {@code "BLE"} or {@code "BT"} (classic) &mdash; how the device was seen. */
    public final String kind;
    /**
     * Advertised transmit power at 1 m, dBm, or {@link Integer#MIN_VALUE} when
     * the device does not advertise it. When present it is a far better 1 m
     * reference than a fixed default.
     */
    public final int txPower;
    /**
     * Deterministic grouping key assigned at ingest: a beacon identity
     * ({@code ibeacon:…}/{@code eddystone:…}) for beacons, otherwise
     * {@code "mac:"+address}. Rotating BLE addresses keep their own per-MAC key
     * here and are merged later by {@link DeviceMerger}.
     */
    public final String identityKey;
    /**
     * Order-independent fingerprint of the advertisement (service UUIDs,
     * manufacturer IDs, name, tx power). Used to link rotating addresses of the
     * same device. Empty for Classic BT.
     */
    public final String fingerprint;
    /** True when the address is a rotating BLE private address (RPA/NRPA). */
    public final boolean rotating;
    /** Epoch milliseconds when the reading was taken. */
    public final long time;

    public Sample(int rssi, double lat, double lng, double alt, String address,
                  String name, String kind, int txPower, String identityKey,
                  String fingerprint, boolean rotating, long time) {
        this.rssi = rssi;
        this.lat = lat;
        this.lng = lng;
        this.alt = alt;
        this.address = address;
        this.name = name;
        this.kind = kind;
        this.txPower = txPower;
        this.identityKey = identityKey;
        this.fingerprint = fingerprint;
        this.rotating = rotating;
        this.time = time;
    }
}
