bt2cot

_________________________________________________________________
PURPOSE AND CAPABILITIES

bt2cot is an ATAK plugin that scans for nearby Bluetooth devices while the
operator moves through an area, then estimates where each device is and plots it
on the ATAK map as a CoT marker.

It scans both radios at once:
  * BLE (Bluetooth Low Energy) advertisements via a continuous scanner, and
  * Classic Bluetooth via device-discovery inquiry.

Each observation records the device's RSSI together with the operator's GPS
position at that moment. Pressing "Compute & plot" runs a weighted least-squares
trilateration (with a power-weighted-centroid fallback for degenerate geometry)
to estimate each device's location. Markers carry the device name/MAC, sample
count, estimation method, and an accuracy estimate in the CoT `ce` field.

It is the Bluetooth sibling of the wifi2cot plugin (which does the same for
Wi-Fi access points).

Workflow:
  1. Open the plugin and press Start scan.
  2. Walk a loop (not a straight line) around the area to gather 2D geometry.
  3. Press Stop scan, then Compute & plot.

_________________________________________________________________
STATUS

In progress — v0.1, targeting ATAK 5.7.

_________________________________________________________________
POINT OF CONTACTS

niccellular

_________________________________________________________________
PORTS REQUIRED

None. All processing is local to the device; markers are dispatched through
ATAK's internal CoT dispatcher.

_________________________________________________________________
EQUIPMENT REQUIRED

An Android device running ATAK 5.7 with Bluetooth and Location services enabled.

NOTE: On Android 12+, BLUETOOTH_SCAN / BLUETOOTH_CONNECT are runtime permissions.
Plugins run inside ATAK's process and inherit ATAK's granted permissions, so ATAK
itself must hold Bluetooth permission for scanning to succeed; otherwise scans
fail gracefully with a toast. Location services must be on (Android requires it
for Bluetooth scanning to return results).

_________________________________________________________________
EQUIPMENT SUPPORTED

Any discoverable BLE or Classic Bluetooth device (beacons, tags, wearables,
phones, audio devices, IoT). Many modern devices randomize their BLE MAC address;
bt2cot de-duplicates them: beacon identities (iBeacon/Eddystone/AltBeacon) and
stable MACs always collapse to one marker, and a "Merge rotating BLE addresses"
toggle additionally links a device's rotating addresses by advertising
fingerprint and temporal/spatial handoff.

_________________________________________________________________
COMPILATION

Standard ATAK plugin build. Copy template.local.properties to local.properties
and fill in your sdk.dir and takrepo credentials, then:

  ./gradlew assembleCivDebug
  ./gradlew testCivDebugUnitTest   # runs the Trilateration unit tests

_________________________________________________________________
DEVELOPER NOTES

  * Trilateration.java is deliberately free of Android/ATAK dependencies so the
    math can be unit-tested on a plain JVM (see TrilaterationTest).
  * Bluetooth is callback-driven (unlike Wi-Fi's polled, periodic broadcast), so
    a single continuous BLE scan is used and naturally avoids the "too many
    scans" throttle. There is no Developer-options scan-throttle toggle for BLE
    as there is for Wi-Fi.
  * The default 1 m reference RSSI is tuned for BLE (-59 dBm); when a device
    advertises its own tx power, that value is preferred per device.
