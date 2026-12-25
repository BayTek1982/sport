package com.equimaps.capacitor_background_geolocation;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;

import com.getcapacitor.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Liest den Puls von Brustgurten, Pulsbändern und Uhren, die ihn nach dem
 * Bluetooth-Standard "Heart Rate" (Dienst 0x180D) senden.
 */
@SuppressLint("MissingPermission")
class PulsMesser {
    static final UUID DIENST = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    static final UUID WERT = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    static final UUID MELDEN = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    interface Hoerer {
        void wert(int bpm);
        /** sucht, verbunden, getrennt, keinpuls, aus */
        void stand(String s);
    }
    interface Fund { void geraet(String adresse, String name, boolean puls); }

    private final Context c;
    private final Hoerer h;
    private final Handler haupt = new Handler(Looper.getMainLooper());
    private BluetoothGatt gatt = null;
    private String ziel = null;
    private int versuch = 0;
    private ScanCallback suche = null;
    String stand = "getrennt";
    int bpm = 0;
    long zeit = 0;

    PulsMesser(Context c, Hoerer h) { this.c = c; this.h = h; }

    private BluetoothManager manager() { return (BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE); }
    boolean an() {
        try { BluetoothAdapter a = manager().getAdapter(); return a != null && a.isEnabled(); } catch (Exception e) { return false; }
    }
    private void melde(String s) { stand = s; h.stand(s); }

    // ----- Suchen
    void suchen(final Fund f) {
        sucheStopp();
        try {
            // Uhren, die schon mit dem Handy verbunden sind, melden sich oft nicht mehr von selbst
            List<BluetoothDevice> da = new ArrayList<>(manager().getConnectedDevices(BluetoothProfile.GATT));
            da.addAll(manager().getAdapter().getBondedDevices());
            for (BluetoothDevice d : da) if (d.getName() != null && d.getType() != BluetoothDevice.DEVICE_TYPE_CLASSIC) f.geraet(d.getAddress(), d.getName(), false);
        } catch (Exception e) { Logger.error("Puls: verbundene Geräte", e); }
        try {
            BluetoothLeScanner s = manager().getAdapter().getBluetoothLeScanner();
            if (s == null) return;
            suche = new ScanCallback() {
                @Override public void onScanResult(int typ, ScanResult r) {
                    if (r.getScanRecord() == null) return;
                    List<ParcelUuid> u = r.getScanRecord().getServiceUuids();
                    boolean puls = u != null && u.contains(new ParcelUuid(DIENST));
                    String n = r.getScanRecord().getDeviceName();
                    if (n == null) n = r.getDevice().getName();
                    if (n == null && !puls) return;
                    f.geraet(r.getDevice().getAddress(), n == null ? "Pulsmesser" : n, puls);
                }
            };
            s.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), suche);
        } catch (Exception e) { Logger.error("Puls: Suche", e); }
    }
    void sucheStopp() {
        if (suche == null) return;
        try { BluetoothLeScanner s = manager().getAdapter().getBluetoothLeScanner(); if (s != null) s.stopScan(suche); } catch (Exception ignore) {}
        suche = null;
    }

    // ----- Verbinden
    private final Runnable nochmal = this::verbindenJetzt;

    void verbinden(String adresse) {
        if (adresse.equals(ziel) && gatt != null) { h.stand(stand); return; }
        trennen();
        ziel = adresse; versuch = 0;
        verbindenJetzt();
    }

    private void verbindenJetzt() {
        if (ziel == null) return;
        zu();
        if (!an()) { melde("aus"); haupt.postDelayed(nochmal, 10000); return; }
        melde("sucht");
        try {
            BluetoothDevice d = manager().getAdapter().getRemoteDevice(ziel);
            // Erst schnell versuchen, danach im Hintergrund warten, bis das Gerät wieder da ist
            gatt = d.connectGatt(c, versuch++ > 1, rueck, BluetoothDevice.TRANSPORT_LE);
        } catch (Exception e) { Logger.error("Puls: Verbinden", e); haupt.postDelayed(nochmal, 10000); }
    }

    void trennen() {
        ziel = null; bpm = 0; zeit = 0;
        haupt.removeCallbacks(nochmal);
        zu();
        stand = "getrennt";
    }
    private void zu() {
        if (gatt == null) return;
        try { gatt.disconnect(); } catch (Exception ignore) {}
        try { gatt.close(); } catch (Exception ignore) {}
        gatt = null;
    }

    private final BluetoothGattCallback rueck = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int neu) {
            haupt.post(() -> {
                if (g != gatt) return;
                if (neu == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    try { g.discoverServices(); } catch (Exception ignore) {}
                } else if (neu == BluetoothProfile.STATE_DISCONNECTED) {
                    zu();
                    if (ziel == null) return;
                    melde("sucht");
                    haupt.removeCallbacks(nochmal);
                    haupt.postDelayed(nochmal, 3000);
                }
            });
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            haupt.post(() -> {
                if (g != gatt) return;
                BluetoothGattService s = g.getService(DIENST);
                BluetoothGattCharacteristic w = s == null ? null : s.getCharacteristic(WERT);
                if (w == null) { ziel = null; zu(); melde("keinpuls"); return; }
                try {
                    g.setCharacteristicNotification(w, true);
                    BluetoothGattDescriptor d = w.getDescriptor(MELDEN);
                    if (d != null) { d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE); g.writeDescriptor(d); }
                    versuch = 0;
                    melde("verbunden");
                } catch (Exception e) { Logger.error("Puls: Anmelden", e); }
            });
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic w) {
            final int b = lesen(w.getValue());
            haupt.post(() -> {
                if (g != gatt || b < 0) return;
                bpm = b; zeit = System.currentTimeMillis();
                h.wert(b);
            });
        }
    };

    /** Pulswert nach Bluetooth-Standard; -1, wenn nichts Brauchbares drin ist. */
    static int lesen(byte[] v) {
        if (v == null || v.length < 2) return -1;
        int f = v[0], b;
        if ((f & 1) == 0) b = v[1] & 0xff;
        else if (v.length >= 3) b = (v[1] & 0xff) | (v[2] & 0xff) << 8;
        else return -1;
        if ((f & 4) != 0 && (f & 2) == 0) return -1; // kein Hautkontakt
        return b >= 25 && b <= 250 ? b : -1;
    }
}
