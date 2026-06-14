
package com.atakmap.android.bt2cot;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.ParcelUuid;
import android.util.SparseArray;

import com.atakmap.android.maps.MapView;
import com.atakmap.android.dropdown.DropDownMapComponent;
import com.atakmap.coremap.maps.coords.GeoPoint;

import com.atakmap.coremap.log.Log;
import com.atakmap.android.bt2cot.plugin.R;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Wires up the Bluetooth radio layer. Two scanners feed a single per-device
 * sample store keyed by MAC address:
 *
 * <ul>
 *   <li><b>BLE</b> &mdash; a continuous {@link BluetoothLeScanner} with a
 *       {@link ScanCallback}.</li>
 *   <li><b>Classic</b> &mdash; {@link BluetoothAdapter#startDiscovery()} plus a
 *       {@link BroadcastReceiver} for {@link BluetoothDevice#ACTION_FOUND}.
 *       Discovery self-terminates after ~12 s, so it is restarted on
 *       {@link BluetoothAdapter#ACTION_DISCOVERY_FINISHED} while scanning.</li>
 * </ul>
 */
public class bt2cotMapComponent extends DropDownMapComponent {

    private static final String TAG = "bt2cotMapComponent";

    private MapView mapView;

    private bt2cotDropDownReceiver ddr;

    // ATAK application context used for the adapter + receivers. NOTE: the plugin
    // Context passed to onCreate has a null getApplicationContext(), so we must
    // derive a real context from the MapView (the ATAK activity).
    private Context appContext;

    private BluetoothAdapter btAdapter;
    private BluetoothLeScanner leScanner;
    private ScanCallback leCallback;
    private BroadcastReceiver classicReceiver;

    private volatile boolean scanning = false;

    // Single worker so scan callbacks are processed in order off the UI/binder
    // thread (avoids races on `nodes`).
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    // MAC -> observations. Concurrent map + copy-on-write lists so the worker
    // thread can append while the UI thread reads in compute() without locking.
    private static final Map<String, List<Sample>> nodes = new ConcurrentHashMap<>();

    public void onCreate(final Context context, Intent intent,
            final MapView view) {

        context.setTheme(R.style.ATAKPluginTheme);
        super.onCreate(context, intent, view);
        mapView = view;

        ddr = new bt2cotDropDownReceiver(view, context, this);

        Log.d(TAG, "registering the plugin filter");
        com.atakmap.android.ipc.AtakBroadcast.DocumentedIntentFilter ddFilter =
                new com.atakmap.android.ipc.AtakBroadcast.DocumentedIntentFilter();
        ddFilter.addAction(bt2cotDropDownReceiver.SHOW_PLUGIN);
        registerDropDownReceiver(ddr, ddFilter);

        appContext = view.getContext().getApplicationContext();

        final BluetoothManager btManager = (BluetoothManager) appContext
                .getSystemService(Context.BLUETOOTH_SERVICE);
        btAdapter = (btManager != null) ? btManager.getAdapter() : null;
        if (btAdapter == null)
            Log.w(TAG, "no Bluetooth adapter on this device");

        leCallback = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                ingestLe(result);
            }

            @Override
            public void onBatchScanResults(List<ScanResult> results) {
                if (results == null)
                    return;
                for (ScanResult r : results)
                    ingestLe(r);
            }

            @Override
            public void onScanFailed(int errorCode) {
                Log.w(TAG, "BLE scan failed, code=" + errorCode);
            }
        };

        classicReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                final String action = intent.getAction();
                if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                    ingestClassic(intent);
                } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                    // Classic discovery is a one-shot ~12 s inquiry; keep it going.
                    if (scanning)
                        startClassicDiscovery();
                }
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        appContext.registerReceiver(classicReceiver, f);
    }

    /**************************** SCAN CONTROL *****************************/

    /** True if a usable, enabled Bluetooth adapter is present. */
    public boolean isBluetoothReady() {
        try {
            return btAdapter != null && btAdapter.isEnabled();
        } catch (SecurityException e) {
            Log.w(TAG, "no permission to query Bluetooth state", e);
            return false;
        }
    }

    /**
     * Start both the BLE scanner and classic discovery.
     *
     * @return true if at least one scanner started.
     */
    public boolean startScanning() {
        if (!isBluetoothReady())
            return false;
        scanning = true;

        boolean any = false;
        try {
            leScanner = btAdapter.getBluetoothLeScanner();
            if (leScanner != null) {
                ScanSettings settings = new ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .build();
                leScanner.startScan(null, settings, leCallback);
                any = true;
            }
        } catch (SecurityException e) {
            Log.w(TAG, "missing permission for BLE scan", e);
        } catch (IllegalStateException e) {
            Log.w(TAG, "BLE scanner unavailable (adapter off?)", e);
        }

        any |= startClassicDiscovery();
        return any;
    }

    /** Stop both scanners. Safe to call when not scanning. */
    public void stopScanning() {
        scanning = false;
        try {
            if (leScanner != null)
                leScanner.stopScan(leCallback);
        } catch (SecurityException | IllegalStateException e) {
            Log.w(TAG, "stopScan failed", e);
        }
        try {
            if (btAdapter != null && btAdapter.isDiscovering())
                btAdapter.cancelDiscovery();
        } catch (SecurityException e) {
            Log.w(TAG, "cancelDiscovery failed", e);
        }
    }

    private boolean startClassicDiscovery() {
        try {
            if (btAdapter == null)
                return false;
            if (btAdapter.isDiscovering())
                btAdapter.cancelDiscovery();
            return btAdapter.startDiscovery();
        } catch (SecurityException e) {
            Log.w(TAG, "missing permission for classic discovery", e);
            return false;
        }
    }

    /**************************** INGEST *****************************/

    private void ingestLe(ScanResult result) {
        if (!scanning || result == null)
            return;
        BluetoothDevice device = result.getDevice();
        if (device == null || device.getAddress() == null)
            return;
        final String address = device.getAddress();

        int txPower = Integer.MIN_VALUE;
        String name = null;

        // Parse the advertisement into plain types for DeviceIdentity.
        Map<Integer, byte[]> manufacturerData = new HashMap<>();
        Map<String, byte[]> serviceData = new HashMap<>();
        java.util.List<String> serviceUuids = new java.util.ArrayList<>();

        ScanRecord record = result.getScanRecord();
        if (record != null) {
            name = record.getDeviceName();
            int tx = record.getTxPowerLevel();
            if (tx != Integer.MIN_VALUE)
                txPower = tx;

            SparseArray<byte[]> msd = record.getManufacturerSpecificData();
            if (msd != null)
                for (int i = 0; i < msd.size(); i++)
                    manufacturerData.put(msd.keyAt(i), msd.valueAt(i));

            Map<ParcelUuid, byte[]> sd = record.getServiceData();
            if (sd != null)
                for (Map.Entry<ParcelUuid, byte[]> e : sd.entrySet())
                    serviceData.put(e.getKey().getUuid().toString(), e.getValue());

            List<ParcelUuid> uuids = record.getServiceUuids();
            if (uuids != null)
                for (ParcelUuid u : uuids)
                    serviceUuids.add(u.getUuid().toString());
        }

        String beaconId = DeviceIdentity.beaconId(manufacturerData, serviceData);
        boolean rotating = DeviceIdentity.isRotatingAddress(address,
                leAddressType(device));
        String identityKey = DeviceIdentity.identityKey(beaconId, address);
        String fingerprint = DeviceIdentity.fingerprint(serviceUuids,
                manufacturerData.keySet(), name, txPower);

        record(result.getRssi(), address, name, "BLE", txPower,
                identityKey, fingerprint, rotating);
    }

    /**
     * OS-reported BLE address type when available, else unknown. Called
     * reflectively because {@code getAddressType()} is not part of the public SDK
     * on all API levels; when absent we fall back to the bit heuristic in
     * {@link DeviceIdentity#isRotatingAddress}.
     */
    private static int leAddressType(BluetoothDevice device) {
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                Object r = BluetoothDevice.class.getMethod("getAddressType")
                        .invoke(device);
                if (r instanceof Integer)
                    return (Integer) r;
            } catch (Throwable t) {
                // Not present / not permitted -> infer from the address bits.
            }
        }
        return DeviceIdentity.ADDRESS_TYPE_UNKNOWN;
    }

    private void ingestClassic(Intent intent) {
        if (!scanning)
            return;
        BluetoothDevice device = intent
                .getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        if (device == null || device.getAddress() == null)
            return;
        // EXTRA_RSSI is a short; absent -> Short.MIN_VALUE, which we skip.
        short rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI,
                Short.MIN_VALUE);
        if (rssi == Short.MIN_VALUE)
            return;
        String name = null;
        try {
            name = device.getName();
        } catch (SecurityException e) {
            // BLUETOOTH_CONNECT not granted -> fall back to the address.
        }
        final String address = device.getAddress();
        // Classic addresses are stable public MACs: no beacon parse, no rotation.
        record(rssi, address, name, "BT", Integer.MIN_VALUE,
                "mac:" + address, "", false);
    }

    /** Snapshot the observer's GPS fix and append one sample for a device. */
    private void record(int rssi, String address, String name, String kind,
            int txPower, String identityKey, String fingerprint, boolean rotating) {
        // Snapshot the observer position at the moment of the reading; bail if we
        // have no fix (a sample with the wrong position would corrupt the fit).
        com.atakmap.android.maps.Marker self = mapView.getSelfMarker();
        GeoPoint here = (self != null) ? self.getPoint() : null;
        if (here == null || !here.isValid()
                || (Math.abs(here.getLatitude()) < 1e-9
                        && Math.abs(here.getLongitude()) < 1e-9)) {
            Log.d(TAG, "No GPS fix; dropping reading for " + address);
            return;
        }

        final double lat = here.getLatitude();
        final double lng = here.getLongitude();
        final double alt = here.isAltitudeValid() ? here.getAltitude()
                : Double.NaN;
        final long now = System.currentTimeMillis();
        final String nm = (name == null) ? "" : name;

        worker.execute(() -> {
            Sample sample = new Sample(rssi, lat, lng, alt, address, nm, kind,
                    txPower, identityKey, fingerprint, rotating, now);
            // Key by the deterministic identity so beacons / stable MACs collapse
            // immediately; rotating RPAs still get a per-address group here and are
            // merged later by DeviceMerger at compute time.
            nodes.computeIfAbsent(identityKey,
                    k -> new CopyOnWriteArrayList<>()).add(sample);
        });
    }

    /**************************** LIFECYCLE *****************************/

    @Override
    protected void onDestroyImpl(Context context, MapView view) {
        stopScanning();
        try {
            if (classicReceiver != null && appContext != null)
                appContext.unregisterReceiver(classicReceiver);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "classic receiver already unregistered", e);
        }
        worker.shutdownNow();
        super.onDestroyImpl(context, view);
    }

    /**************************** SHARED STATE *****************************/

    public static Map<String, List<Sample>> getNodes() {
        return nodes;
    }

    /** Total readings captured across all devices (for the UI status). */
    public static int totalSamples() {
        int total = 0;
        for (List<Sample> v : nodes.values())
            total += v.size();
        return total;
    }

    /** Wrapper so callers don't fight {@code Map} immutability semantics. */
    public static void clearNodes() {
        nodes.clear();
    }
}
