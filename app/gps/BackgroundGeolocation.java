package com.equimaps.capacitor_background_geolocation;

// Grundlage: @capacitor-community/background-geolocation 2.0.1 (MIT-Lizenz),
// für Bayazit Sport erweitert (siehe BackgroundGeolocationService.java).

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.graphics.Color;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.View;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

import androidx.core.view.WindowCompat;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;

@CapacitorPlugin(
        name = "BackgroundGeolocation",
        permissions = {
                @Permission(strings = {Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION}, alias = "location"),
                @Permission(strings = {"android.permission.POST_NOTIFICATIONS"}, alias = "anzeige"),
                @Permission(strings = {"android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"}, alias = "bluetooth")
        }
)
public class BackgroundGeolocation extends Plugin {
    private BackgroundGeolocationService.LocalBinder service = null;
    private boolean stoppedWithoutPermissions = false;
    private ServiceReceiver receiver = null;

    private final ServiceConnection verbindung = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = (BackgroundGeolocationService.LocalBinder) binder;
            service.aufraeumen();
        }
        @Override public void onServiceDisconnected(ComponentName name) { service = null; }
    };

    @Override
    public void load() {
        super.load();
        NotificationManager m = (NotificationManager) getContext().getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel c = new NotificationChannel(BackgroundGeolocationService.KANAL, "Training-Aufzeichnung", NotificationManager.IMPORTANCE_DEFAULT);
        c.enableLights(false);
        c.enableVibration(false);
        c.setSound(null, null);
        c.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
        m.createNotificationChannel(c);
        m.deleteNotificationChannel("live"); // alte zweite Anzeige

        getContext().bindService(new Intent(getContext(), BackgroundGeolocationService.class), verbindung, Context.BIND_AUTO_CREATE);
        BackgroundGeolocationService.pulsHoerer = (bpm, stand) -> {
            JSObject o = new JSObject();
            o.put("bpm", bpm); o.put("stand", stand);
            notifyListeners("puls", o);
        };
        receiver = new ServiceReceiver();
        LocalBroadcastManager.getInstance(getContext()).registerReceiver(receiver, new IntentFilter(BackgroundGeolocationService.ACTION_BROADCAST));
    }

    @PluginMethod(returnType = PluginMethod.RETURN_CALLBACK)
    public void addWatcher(final PluginCall call) {
        if (service == null) { call.reject("Service not running."); return; }
        call.setKeepAlive(true);
        if (getPermissionState("location") != PermissionState.GRANTED) {
            if (call.getBoolean("requestPermissions", true)) requestPermissionForAlias("location", call, "locationPermissionsCallback");
            else { call.reject("Permission denied.", "NOT_AUTHORIZED"); return; }
        } else if (!isLocationEnabled(getContext())) {
            call.reject("Location services disabled.", "GPS_OFF");
            return;
        }
        service.addWatcher(call.getCallbackId(), call.getString("backgroundTitle", "Bayazit Sport"), call.getString("backgroundMessage"), call.getFloat("distanceFilter", 0f));
    }

    @PermissionCallback
    private void locationPermissionsCallback(PluginCall call) {
        if (getPermissionState("location") != PermissionState.GRANTED) { call.reject("User denied location permission", "NOT_AUTHORIZED"); return; }
        if (service != null) { service.onPermissionsGranted(); stoppedWithoutPermissions = false; }
    }

    @PluginMethod()
    public void removeWatcher(PluginCall call) {
        String id = call.getString("id");
        if (id == null) { call.reject("Missing id."); return; }
        if (service != null) service.removeWatcher(id);
        PluginCall saved = getBridge().getSavedCall(id);
        if (saved != null) saved.release(getBridge());
        call.resolve();
    }

    /** Gespeicherte Punkte abholen, dazu den Stand der Ansagen. */
    @PluginMethod()
    public void drain(PluginCall call) {
        JSObject ret = new JSObject();
        // Auf dem Haupt-Faden, damit kein Punkt zwischen Abholen und Stand rutscht
        getActivity().runOnUiThread(() -> {
            JSArray arr = new JSArray();
            for (Location l : BackgroundGeolocationService.abholen(getContext())) arr.put(formatLocation(l));
            ret.put("locations", arr);
            JSArray pu = new JSArray();
            for (long[] w : BackgroundGeolocationService.pulsAbholen()) { JSArray e = new JSArray(); e.put(w[0]); e.put(w[1]); pu.put(e); }
            ret.put("puls", pu);
            TrainingsKern k = service == null ? null : service.kern();
            if (k != null) {
                JSObject s = new JSObject();
                s.put("nD", k.nD); s.put("nT", k.nT); s.put("segD", k.segD); s.put("segT", k.segT); s.put("dist", k.dist);
                ret.put("stand", s);
            }
            call.resolve(ret);
        });
    }

    /** Laufendes Training an Android übergeben (Start, Pause, Weiter, Einstellungen). */
    @PluginMethod()
    public void training(PluginCall call) {
        if (service == null) { call.reject("Service not running."); return; }
        JSONObject o = call.getData();
        TrainingsKern k = new TrainingsKern();
        k.name = o.optString("name", "Training");
        k.gps = o.optBoolean("gps"); k.tempoAlsKmh = o.optBoolean("kmh"); k.stimme = o.optBoolean("stimme");
        k.anzeige = o.optBoolean("anzeige", true); k.autoPause = o.optBoolean("autoPause");
        k.vmax = o.optDouble("vmax", 12); k.gewicht = o.optDouble("gewicht", 80);
        k.start = o.optLong("start"); k.run = o.optLong("run"); k.lt = o.optLong("lt"); k.acc = o.optDouble("acc", 0);
        k.still = o.optDouble("still", 0); k.mvG = o.optDouble("mvG", 0); k.nearG = o.optDouble("nearG", 0);
        k.dist = o.optDouble("dist", 0); k.brk = o.optBoolean("brk");
        k.nD = o.optInt("nD"); k.nT = o.optInt("nT"); k.segD = o.optDouble("segD", 0); k.segT = o.optDouble("segT", 0);
        k.voDist = o.optInt("voDist"); k.voTime = o.optInt("voTime");
        k.voPace = o.optBoolean("voPace"); k.voZeit = o.optBoolean("voZeit"); k.voSplit = o.optBoolean("voSplit"); k.voKcal = o.optBoolean("voKcal"); k.voPuls = o.optBoolean("voPuls");
        JSONArray l = o.optJSONArray("last");
        if (l != null && l.length() >= 2) k.last = new double[]{l.optDouble(0), l.optDouble(1)};
        JSONArray m = o.optJSONArray("met");
        if (m != null) {
            k.met = new double[m.length()][];
            for (int i = 0; i < m.length(); i++) k.met[i] = new double[]{m.optJSONArray(i).optDouble(0), m.optJSONArray(i).optDouble(1)};
        }
        getActivity().runOnUiThread(() -> {
            service.training(k, o.optString("farbe", null), o.optString("stimmeName", ""), (float) o.optDouble("rate", 1));
            call.resolve();
        });
    }

    @PluginMethod()
    public void trainingEnde(PluginCall call) {
        getActivity().runOnUiThread(() -> { if (service != null) service.trainingEnde(); call.resolve(); });
    }

    @PluginMethod()
    public void status(PluginCall call) {
        JSObject r = new JSObject();
        r.put("bereit", service != null);
        r.put("aktiv", service != null && service.aktiv());
        call.resolve(r);
    }

    @PluginMethod()
    public void anzeigeErlauben(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("anzeige") != PermissionState.GRANTED) requestPermissionForAlias("anzeige", call, "anzeigeFertig");
        else call.resolve();
    }
    @PermissionCallback
    private void anzeigeFertig(PluginCall call) { call.resolve(); }

    // ----- Puls über Bluetooth
    private boolean blauOk() { return Build.VERSION.SDK_INT < 31 || getPermissionState("bluetooth") == PermissionState.GRANTED; }

    @PluginMethod()
    public void pulsSuchen(PluginCall call) {
        if (!blauOk()) { requestPermissionForAlias("bluetooth", call, "blauFertig"); return; }
        if (service == null) { call.reject("Service not running."); return; }
        PulsMesser p = service.pulsMesser();
        if (!p.an()) { call.reject("Bluetooth ist aus", "AUS"); return; }
        p.suchen((adresse, name, puls) -> {
            JSObject o = new JSObject();
            o.put("id", adresse); o.put("name", name); o.put("puls", puls);
            notifyListeners("pulsFund", o);
        });
        call.resolve();
    }
    @PermissionCallback
    private void blauFertig(PluginCall call) {
        if (!blauOk()) { call.reject("Bluetooth nicht erlaubt", "NICHT_ERLAUBT"); return; }
        pulsSuchen(call);
    }
    @PluginMethod()
    public void pulsSucheStopp(PluginCall call) {
        if (service != null) service.pulsMesser().sucheStopp();
        call.resolve();
    }
    @PluginMethod()
    public void pulsVerbinden(PluginCall call) {
        String id = call.getString("id");
        if (id == null) { call.reject("Missing id."); return; }
        if (service == null) { call.reject("Service not running."); return; }
        if (!blauOk()) { call.reject("Bluetooth nicht erlaubt", "NICHT_ERLAUBT"); return; }
        getActivity().runOnUiThread(() -> { if (service != null) service.pulsMesser().verbinden(id); call.resolve(); });
    }
    @PluginMethod()
    public void pulsTrennen(PluginCall call) {
        getActivity().runOnUiThread(() -> { if (service != null) service.pulsMesser().trennen(); call.resolve(); });
    }

    /** Akku-Sparen: abfragen und auf Wunsch die Android-Frage öffnen. */
    @PluginMethod()
    public void akku(PluginCall call) {
        PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
        boolean frei = pm.isIgnoringBatteryOptimizations(getContext().getPackageName());
        if (!frei && call.getBoolean("fragen", false)) {
            try {
                getActivity().startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getContext().getPackageName())));
            } catch (Exception e) { einstellungen(); }
        }
        JSObject r = new JSObject();
        r.put("frei", frei);
        call.resolve(r);
    }

    /** Sicherung im Download-Ordner ablegen. */
    @PluginMethod()
    public void speichern(PluginCall call) {
        String name = call.getString("name", "bayazit-sport-sicherung.json"), text = call.getString("text", "");
        try {
            JSObject r = new JSObject();
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri u = getContext().getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (u == null) throw new Exception("kein Zugriff");
                try (OutputStream o = getContext().getContentResolver().openOutputStream(u)) { o.write(text.getBytes("UTF-8")); }
                r.put("ort", "Downloads");
            } else {
                File f = new File(getContext().getExternalFilesDir(null), name);
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(text.getBytes("UTF-8")); }
                r.put("ort", f.getPath());
            }
            call.resolve(r);
        } catch (Exception e) { call.reject("Speichern fehlgeschlagen: " + e.getMessage()); }
    }

    /** Statusleiste an das Farbschema anpassen. */
    @PluginMethod()
    public void leiste(PluginCall call) {
        boolean hell = call.getBoolean("hell", false);
        String farbe = call.getString("farbe", "#0b0f14");
        getActivity().runOnUiThread(() -> {
            try {
                int f = Color.parseColor(farbe);
                View d = getActivity().getWindow().getDecorView();
                d.setBackgroundColor(f);
                View w = getBridge().getWebView();
                w.setBackgroundColor(f);
                if (w.getParent() instanceof View) ((View) w.getParent()).setBackgroundColor(f);
                WindowCompat.getInsetsController(getActivity().getWindow(), d).setAppearanceLightStatusBars(hell);
                WindowCompat.getInsetsController(getActivity().getWindow(), d).setAppearanceLightNavigationBars(hell);
            } catch (Exception ignore) {}
            call.resolve();
        });
    }

    private void einstellungen() {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        i.setData(Uri.fromParts("package", getContext().getPackageName(), null));
        getActivity().startActivity(i);
    }
    @PluginMethod()
    public void openSettings(PluginCall call) { einstellungen(); call.resolve(); }

    private static boolean isLocationEnabled(Context context) {
        LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 28) return lm != null && lm.isLocationEnabled();
        return lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
    }

    private static JSObject formatLocation(Location l) {
        JSObject o = new JSObject();
        o.put("latitude", l.getLatitude());
        o.put("longitude", l.getLongitude());
        o.put("accuracy", l.hasAccuracy() ? (double) l.getAccuracy() : JSONObject.NULL);
        o.put("altitude", l.hasAltitude() ? l.getAltitude() : JSONObject.NULL);
        o.put("time", l.getTime());
        return o;
    }

    private class ServiceReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            PluginCall call = getBridge().getSavedCall(intent.getStringExtra("id"));
            Location l = intent.getParcelableExtra("location");
            if (call != null && l != null) call.resolve(formatLocation(l));
        }
    }

    @Override
    protected void handleOnResume() {
        if (service != null && stoppedWithoutPermissions && getPermissionState("location") == PermissionState.GRANTED) service.onPermissionsGranted();
        super.handleOnResume();
    }
    @Override
    protected void handleOnPause() {
        stoppedWithoutPermissions = getPermissionState("location") != PermissionState.GRANTED;
        super.handleOnPause();
    }
    @Override
    protected void handleOnDestroy() {
        try { LocalBroadcastManager.getInstance(getContext()).unregisterReceiver(receiver); } catch (Exception ignore) {}
        BackgroundGeolocationService.pulsHoerer = null;
        // Dienst beendet sich selbst, wenn kein Training läuft (onUnbind)
        try { getContext().unbindService(verbindung); } catch (Exception ignore) {}
        super.handleOnDestroy();
    }
}
