
package com.atakmap.android.bt2cot;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.TextView;
import android.widget.Toast;

import com.atakmap.android.cot.CotMapComponent;
import com.atakmap.coremap.cot.event.CotDetail;
import com.atakmap.coremap.cot.event.CotEvent;
import com.atakmap.coremap.cot.event.CotPoint;

import com.atak.plugins.impl.PluginLayoutInflater;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.bt2cot.plugin.R;
import com.atakmap.android.dropdown.DropDown.OnStateListener;
import com.atakmap.android.dropdown.DropDownReceiver;

import com.atakmap.coremap.log.Log;
import com.atakmap.coremap.maps.time.CoordinatedTime;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;

public class bt2cotDropDownReceiver extends DropDownReceiver implements
        OnStateListener {

    public static final String TAG = "bt2cotDropDownReceiver";

    public static final String SHOW_PLUGIN = "com.atakmap.android.bt2cot.SHOW_PLUGIN";

    private final View templateView;
    private final Context pluginContext;
    private final bt2cotMapComponent mc;

    private final Button start, stop, guess;
    private final TextView status;
    private final CompoundButton mergeToggle;

    /** Bluetooth is callback-driven, so a light timer just refreshes the counts. */
    private static final long UI_REFRESH_MS = 1000L;
    private Timer uiTimer;
    private volatile boolean scanning = false;

    /**************************** CONSTRUCTOR *****************************/

    public bt2cotDropDownReceiver(final MapView mapView,
            final Context context, final bt2cotMapComponent mc) {
        super(mapView);
        this.pluginContext = context;
        this.mc = mc;

        templateView = PluginLayoutInflater.inflate(context, R.layout.main_layout, null);

        start = templateView.findViewById(R.id.start);
        stop = templateView.findViewById(R.id.stop);
        guess = templateView.findViewById(R.id.guess);
        status = templateView.findViewById(R.id.status);
        mergeToggle = templateView.findViewById(R.id.merge_toggle);

        setControlsForIdle();
    }

    /**************************** PUBLIC METHODS *****************************/

    public void disposeImpl() {
        stopScanning();
    }

    /**************************** INHERITED METHODS *****************************/

    @Override
    public void onReceive(Context context, Intent intent) {

        final String action = intent.getAction();
        if (action == null)
            return;

        if (action.equals(SHOW_PLUGIN)) {
            Log.d(TAG, "showing plugin drop down");
            showDropDown(templateView, HALF_WIDTH, FULL_HEIGHT, FULL_WIDTH,
                    HALF_HEIGHT, false, this);

            start.setOnClickListener(view -> startScanning());
            stop.setOnClickListener(view -> stopScanning());
            guess.setOnClickListener(view -> compute());

            updateStatus();
        }
    }

    /**************************** SCANNING *****************************/

    private void startScanning() {
        if (scanning)
            return;
        if (!mc.isBluetoothReady()) {
            toast("Bluetooth is off — enable it and try again");
            return;
        }
        Log.d(TAG, "Starting scan");
        bt2cotMapComponent.clearNodes();

        if (!mc.startScanning()) {
            toast("Could not start scanning — check Bluetooth permissions");
            return;
        }
        scanning = true;
        setControlsForScanning();
        toast("Scanning started — walk the area to gather signal");

        uiTimer = new Timer();
        uiTimer.schedule(new TimerTask() {
            @Override
            public void run() {
                status.post(() -> updateStatus());
            }
        }, UI_REFRESH_MS, UI_REFRESH_MS);
    }

    private void stopScanning() {
        if (!scanning)
            return;
        Log.d(TAG, "Stopping scan");
        scanning = false;
        if (uiTimer != null) {
            uiTimer.cancel();
            uiTimer = null;
        }
        mc.stopScanning();
        setControlsForIdle();
        updateStatus();
        toast("Scanning stopped");
    }

    /**************************** ESTIMATION *****************************/

    /** Cluster the captured tracks, estimate each device's position, plot markers. */
    public void compute() {
        Log.d(TAG, "In compute");

        final Map<String, List<Sample>> nodes = bt2cotMapComponent.getNodes();
        if (nodes.isEmpty()) {
            toast("No devices captured yet — start a scan first");
            return;
        }

        // One Track per ingest identity key, then collapse rotating RPAs.
        List<DeviceMerger.Track> tracks = new ArrayList<>();
        for (Map.Entry<String, List<Sample>> entry : nodes.entrySet()) {
            final List<Sample> samples = entry.getValue();
            if (samples != null && !samples.isEmpty())
                tracks.add(DeviceMerger.Track.of(entry.getKey(), samples));
        }

        boolean heuristic = mergeToggle != null && mergeToggle.isChecked();
        List<DeviceMerger.Cluster> clusters = DeviceMerger.cluster(tracks,
                DeviceMerger.Options.defaults(heuristic));

        int emitted = 0;
        for (DeviceMerger.Cluster cluster : clusters) {
            Trilateration.Estimate est = Trilateration.estimate(cluster.samples);
            if (est == null)
                continue;
            if (dispatch(est, cluster))
                emitted++;
        }

        Log.d(TAG, "Plotted " + emitted + " devices from " + tracks.size()
                + " tracks (heuristic=" + heuristic + ")");
        toast("Plotted " + emitted + " device(s) from " + tracks.size() + " tracks");
        updateStatus();
    }

    private boolean dispatch(Trilateration.Estimate est,
            DeviceMerger.Cluster cluster) {
        // Derive display fields from the (possibly merged) samples.
        String name = "";
        long latest = Long.MIN_VALUE;
        boolean sawBle = false, sawBt = false;
        java.util.Set<String> addresses = new java.util.HashSet<>();
        for (Sample s : cluster.samples) {
            addresses.add(s.address);
            if ("BT".equals(s.kind)) sawBt = true; else sawBle = true;
            if (s.name != null && !s.name.isEmpty() && s.time >= latest) {
                latest = s.time;
                name = s.name;
            }
        }
        String kind = sawBle && sawBt ? "BLE+Classic" : (sawBt ? "Classic" : "BLE");
        String identityType = identityType(cluster.key, addresses.size());
        String repAddress = addresses.iterator().next();
        String label = name.isEmpty() ? repAddress : name;

        CotEvent cotEvent = new CotEvent();

        CoordinatedTime time = new CoordinatedTime();
        cotEvent.setTime(time);
        cotEvent.setStart(time);
        cotEvent.setStale(time.addMinutes(90));

        // Stable, namespaced UID keyed by the cluster identity so re-running
        // compute() updates the same marker instead of spawning duplicates.
        cotEvent.setUID("bt2cot." + cluster.key);
        cotEvent.setType("a-u-G"); // atom, unknown affiliation, ground
        cotEvent.setHow("m-g");

        double ce = Double.isNaN(est.ce) ? CotPoint.UNKNOWN : Math.max(1.0, est.ce);
        CotPoint cotPoint = new CotPoint(est.lat, est.lng, CotPoint.UNKNOWN, ce,
                CotPoint.UNKNOWN);
        cotEvent.setPoint(cotPoint);

        CotDetail detail = new CotDetail("detail");
        cotEvent.setDetail(detail);

        CotDetail contact = new CotDetail("contact");
        contact.setAttribute("callsign", label);
        detail.addChild(contact);

        // Tell ATAK this position is calculated, not a real GPS fix.
        CotDetail precision = new CotDetail("precisionlocation");
        precision.setAttribute("geopointsrc", "CALC");
        precision.setAttribute("altsrc", "???");
        detail.addChild(precision);

        CotDetail remarks = new CotDetail("remarks");
        remarks.setAttribute("source", "bt2cot");
        remarks.setInnerText(String.format(Locale.US,
                "Name: %s\nIdentity: %s\nAddresses: %d\nType: %s\nSamples: %d\nMethod: %s\nEst. accuracy: %s",
                name.isEmpty() ? "(unknown)" : name,
                identityType, addresses.size(), kind, est.sampleCount, est.method,
                Double.isNaN(est.ce) ? "unknown"
                        : String.format(Locale.US, "%.0f m", est.ce)));
        detail.addChild(remarks);

        if (cotEvent.isValid()) {
            CotMapComponent.getInternalDispatcher().dispatch(cotEvent);
            return true;
        }
        Log.e(TAG, "cotEvent was not valid for " + cluster.key);
        return false;
    }

    /** Human-readable description of how a cluster was identified. */
    private static String identityType(String key, int addressCount) {
        if (key.startsWith("ibeacon:")) return "iBeacon";
        if (key.startsWith("eddystone:")) return "Eddystone";
        if (key.startsWith("altbeacon:")) return "AltBeacon";
        if (addressCount > 1)
            return "merged rotating BLE (×" + addressCount + ")";
        return "MAC";
    }

    /**************************** UI HELPERS *****************************/

    private void updateStatus() {
        if (status == null)
            return;
        int tracks = bt2cotMapComponent.getNodes().size();
        int samples = bt2cotMapComponent.totalSamples();
        String text = scanning
                ? String.format(Locale.US, "Scanning…  %d tracks · %d samples", tracks, samples)
                : (tracks == 0 ? "Idle — press Start to scan"
                        : String.format(Locale.US, "Ready — %d tracks · %d samples · press Compute", tracks, samples));
        status.setText(text);
    }

    private void setControlsForScanning() {
        start.setEnabled(false);
        stop.setEnabled(true);
        guess.setEnabled(true);
        updateStatus();
    }

    private void setControlsForIdle() {
        start.setEnabled(true);
        stop.setEnabled(false);
        guess.setEnabled(true);
        updateStatus();
    }

    private void toast(String msg) {
        Toast.makeText(getMapView().getContext(), msg, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onDropDownSelectionRemoved() {
    }

    @Override
    public void onDropDownVisible(boolean v) {
        if (v)
            updateStatus();
    }

    @Override
    public void onDropDownSizeChanged(double width, double height) {
    }

    @Override
    public void onDropDownClose() {
    }

    public boolean isScanning() {
        return scanning;
    }
}
