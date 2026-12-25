package com.equimaps.capacitor_background_geolocation;

// Grundlage: @capacitor-community/background-geolocation 2.0.1 (MIT-Lizenz).
// Für Bayazit Sport erweitert: Punkte werden gespeichert, auch wenn die
// Oberfläche schläft; Ansagen und Live-Anzeige laufen direkt in Android;
// die Aufzeichnung überlebt es, wenn Android das Fenster schließt.

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.Location;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import com.getcapacitor.Logger;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;

import androidx.core.content.ContextCompat;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;

public class BackgroundGeolocationService extends Service {
    static final String ACTION_BROADCAST = BackgroundGeolocationService.class.getPackage().getName() + ".broadcast";
    static final String KANAL = BackgroundGeolocationService.class.getPackage().getName();
    static final int NOTIFICATION_ID = 28351;

    private final IBinder binder = new LocalBinder();
    private final Handler uhr = new Handler(Looper.getMainLooper());

    // ----- Punkte-Speicher: im Speicher und als Datei, falls Android die App beendet
    private static final ArrayList<Location> BUFFER = new ArrayList<>();
    private static boolean geladen = false;

    private static File datei(Context c) { return new File(c.getFilesDir(), "gps-punkte.txt"); }

    private static void laden(Context c) {
        if (geladen) return;
        geladen = true;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(datei(c))))) {
            String z;
            while ((z = r.readLine()) != null) {
                String[] a = z.split(";");
                if (a.length < 5) continue;
                try {
                    Location l = new Location("datei");
                    l.setTime(Long.parseLong(a[0]));
                    l.setLatitude(Double.parseDouble(a[1]));
                    l.setLongitude(Double.parseDouble(a[2]));
                    l.setAccuracy(Float.parseFloat(a[3]));
                    if (!a[4].equals("x")) l.setAltitude(Double.parseDouble(a[4]));
                    BUFFER.add(l);
                } catch (NumberFormatException ignore) {}
            }
        } catch (Exception ignore) {}
    }

    private static void merken(Context c, Location l) {
        synchronized (BUFFER) {
            laden(c);
            BUFFER.add(l);
            if (BUFFER.size() > 45000) BUFFER.remove(0);
            try (FileOutputStream f = new FileOutputStream(datei(c), true)) {
                String z = l.getTime() + ";" + l.getLatitude() + ";" + l.getLongitude() + ";"
                        + (l.hasAccuracy() ? l.getAccuracy() : 10) + ";" + (l.hasAltitude() ? "" + l.getAltitude() : "x") + "\n";
                f.write(z.getBytes("UTF-8"));
            } catch (Exception ignore) {}
        }
    }

    /** Alle gespeicherten Punkte abholen und den Speicher leeren. */
    static ArrayList<Location> abholen(Context c) {
        synchronized (BUFFER) {
            laden(c);
            ArrayList<Location> a = new ArrayList<>(BUFFER);
            BUFFER.clear();
            try { datei(c).delete(); } catch (Exception ignore) {}
            return a;
        }
    }

    // ----- Puls: Werte sammeln, bis die Oberfläche sie abholt
    interface PulsHoerer { void neu(int bpm, String stand); }
    static PulsHoerer pulsHoerer = null;
    private static final ArrayList<long[]> PULS = new ArrayList<>();
    static ArrayList<long[]> pulsAbholen() {
        synchronized (PULS) { ArrayList<long[]> a = new ArrayList<>(PULS); PULS.clear(); return a; }
    }
    private PulsMesser pulsMesser = null;
    private PulsMesser puls() {
        if (pulsMesser == null) pulsMesser = new PulsMesser(getApplicationContext(), new PulsMesser.Hoerer() {
            @Override public void wert(int b) {
                long t = System.currentTimeMillis();
                if (kern != null) {
                    kern.puls = b; kern.pulsT = t;
                    synchronized (PULS) {
                        if (PULS.isEmpty() || t - PULS.get(PULS.size() - 1)[0] >= 2000) PULS.add(new long[]{t, b});
                        if (PULS.size() > 30000) PULS.remove(0);
                    }
                }
                if (pulsHoerer != null) pulsHoerer.neu(b, "verbunden");
            }
            @Override public void stand(String s) { if (pulsHoerer != null) pulsHoerer.neu(0, s); }
        });
        return pulsMesser;
    }
    private void pulsWeg() { if (pulsMesser != null) { pulsMesser.sucheStopp(); pulsMesser.trennen(); } }

    // ----- Laufendes Training
    private TrainingsKern kern = null;
    private String farbe = null, stimmeName = "";
    private float sprechTempo = 1f;
    private TextToSpeech tts = null;
    private boolean ttsBereit = false;
    private String wartet = null;
    private int tick = 0;
    private AudioFocusRequest fokus = null;

    private final Runnable takt = new Runnable() {
        @Override
        public void run() {
            if (kern == null) return;
            ansagen();
            if (++tick % 3 == 0) zeigen();
            uhr.postDelayed(this, 1000);
        }
    };

    private void ansagen() {
        if (kern == null) return;
        String s = kern.faellig(System.currentTimeMillis());
        if (s != null) sprechen(s);
    }

    private void ttsStarten() {
        if (tts != null) return;
        tts = new TextToSpeech(getApplicationContext(), status -> {
            if (status != TextToSpeech.SUCCESS || tts == null) return;
            tts.setLanguage(Locale.GERMANY);
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) { fokusWeg(); }
                @Override public void onError(String id) { fokusWeg(); }
            });
            ttsBereit = true;
            if (wartet != null) { String w = wartet; wartet = null; sprechen(w); }
        });
    }

    private void sprechen(String s) {
        if (!ttsBereit) { wartet = s; ttsStarten(); return; }
        try {
            if (!stimmeName.isEmpty() && tts.getVoices() != null) {
                for (Voice v : tts.getVoices()) if (v.getName().equals(stimmeName)) { tts.setVoice(v); break; }
            }
            tts.setSpeechRate(sprechTempo);
            // Musik kurz leiser machen
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            fokusWeg();
            fokus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).build();
            am.requestAudioFocus(fokus);
            if (tts.speak(s, TextToSpeech.QUEUE_ADD, null, "sport") != TextToSpeech.SUCCESS) fokusWeg();
        } catch (Exception e) { Logger.error("Ansage", e); fokusWeg(); }
    }

    private synchronized void fokusWeg() {
        try {
            if (fokus != null) ((AudioManager) getSystemService(AUDIO_SERVICE)).abandonAudioFocusRequest(fokus);
        } catch (Exception ignore) {}
        fokus = null;
    }

    private Notification.Builder grund() {
        Notification.Builder b = new Notification.Builder(this, KANAL)
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_WORKOUT);
        int icon = getResources().getIdentifier("ic_stat_sport", "drawable", getPackageName());
        b.setSmallIcon(icon != 0 ? icon : getApplicationInfo().icon);
        try { if (farbe != null) b.setColor(Color.parseColor(farbe)); } catch (Exception ignore) {}
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        Intent i = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (i != null) {
            i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            b.setContentIntent(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        }
        return b;
    }

    private Notification trainingsAnzeige() {
        Notification.Builder b = grund();
        if (kern.anzeige) {
            String t = kern.text(System.currentTimeMillis());
            b.setContentTitle(kern.titel()).setContentText(t).setStyle(new Notification.BigTextStyle().bigText(t));
        } else b.setContentTitle("Bayazit Sport zeichnet auf").setContentText("Tippen zum Öffnen");
        return b.build();
    }

    private void zeigen() {
        try {
            if (kern != null) ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIFICATION_ID, trainingsAnzeige());
        } catch (Exception ignore) {}
    }

    private boolean darfOrten() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    // ----- Handy wach halten
    private PowerManager.WakeLock wakeLock;
    private void wach() {
        try {
            if (wakeLock == null) wakeLock = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bayazitsport:gps");
            if (!wakeLock.isHeld()) wakeLock.acquire(12 * 60 * 60 * 1000L);
        } catch (Exception ignore) {}
    }
    private void schlafen() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignore) {}
    }

    // ----- GPS-Beobachter
    private class Watcher {
        String id;
        FusedLocationProviderClient client;
        LocationRequest locationRequest;
        LocationCallback locationCallback;
        Notification backgroundNotification;
    }
    private final LinkedHashSet<Watcher> watchers = new LinkedHashSet<>();

    @Override public IBinder onBind(Intent intent) { return binder; }
    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_NOT_STICKY; }

    @Override
    public boolean onUnbind(Intent intent) {
        // Läuft ein Training, zeichnen wir weiter auf – auch ohne Fenster.
        if (kern == null) { alleWeg(); pulsWeg(); schlafen(); stopSelf(); }
        return false;
    }

    @Override
    public void onDestroy() {
        alleWeg(); pulsWeg(); uhr.removeCallbacksAndMessages(null); schlafen(); fokusWeg();
        if (tts != null) { try { tts.shutdown(); } catch (Exception ignore) {} tts = null; }
        super.onDestroy();
    }

    private void alleWeg() {
        for (Watcher w : watchers) w.client.removeLocationUpdates(w.locationCallback);
        watchers.clear();
    }

    private void vordergrund() {
        Notification n = null;
        if (kern != null) n = trainingsAnzeige();
        else for (Watcher w : watchers) if (w.backgroundNotification != null) n = w.backgroundNotification;
        if (n == null) { stopForeground(true); schlafen(); return; }
        if (!darfOrten()) { if (kern != null) { zeigen(); wach(); } return; }
        try { startForeground(NOTIFICATION_ID, n); wach(); }
        catch (Exception e) { Logger.error("Vordergrund-Dienst", e); zeigen(); }
    }

    private void anfordern(Watcher w) {
        try {
            w.client.requestLocationUpdates(w.locationRequest, w.locationCallback, Looper.getMainLooper());
        } catch (SecurityException ignore) {}
    }

    public class LocalBinder extends Binder {
        void addWatcher(final String id, String titel, String text, float distanceFilter) {
            LocationRequest r = new LocationRequest();
            r.setMaxWaitTime(1000);
            r.setInterval(1000);
            r.setPriority(LocationRequest.PRIORITY_HIGH_ACCURACY);
            r.setSmallestDisplacement(distanceFilter);
            Watcher w = new Watcher();
            w.id = id;
            w.client = LocationServices.getFusedLocationProviderClient(BackgroundGeolocationService.this);
            w.locationRequest = r;
            w.locationCallback = new LocationCallback() {
                @Override
                public void onLocationResult(LocationResult result) {
                    for (Location l : result.getLocations()) {
                        // GPS-Uhr und Handy-Uhr können abweichen: auf die Handy-Uhr umrechnen
                        l.setTime(System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos()) / 1000000L);
                        merken(getApplicationContext(), l);
                        if (kern != null) kern.punkt(l.getTime(), l.getLatitude(), l.getLongitude(), l.hasAccuracy() ? l.getAccuracy() : 10);
                    }
                    ansagen();
                    Intent i = new Intent(ACTION_BROADCAST);
                    i.putExtra("location", result.getLastLocation());
                    i.putExtra("id", id);
                    LocalBroadcastManager.getInstance(getApplicationContext()).sendBroadcast(i);
                }
            };
            if (text != null) w.backgroundNotification = grund().setContentTitle(titel).setContentText(text).build();
            watchers.add(w);
            anfordern(w);
            vordergrund();
        }

        void removeWatcher(String id) {
            for (Watcher w : watchers) {
                if (w.id.equals(id)) {
                    w.client.removeLocationUpdates(w.locationCallback);
                    watchers.remove(w);
                    vordergrund();
                    return;
                }
            }
        }

        /** Alte Beobachter eines geschlossenen Fensters entfernen. */
        void aufraeumen() { alleWeg(); }

        void onPermissionsGranted() {
            for (Watcher w : watchers) {
                w.client.removeLocationUpdates(w.locationCallback);
                anfordern(w);
            }
            vordergrund();
        }

        boolean aktiv() { return kern != null; }
        TrainingsKern kern() { return kern; }
        PulsMesser pulsMesser() { return puls(); }

        void training(TrainingsKern k, String farbeNeu, String stimmeNeu, float tempo) {
            // Punkte nachrechnen, die die Oberfläche noch nicht abgeholt hat
            synchronized (BUFFER) {
                for (Location l : BUFFER) k.punkt(l.getTime(), l.getLatitude(), l.getLongitude(), l.hasAccuracy() ? l.getAccuracy() : 10);
            }
            boolean neu = kern == null;
            if (neu) pulsAbholen();
            if (pulsMesser != null) { k.puls = pulsMesser.bpm; k.pulsT = pulsMesser.zeit; }
            kern = k; farbe = farbeNeu; stimmeName = stimmeNeu == null ? "" : stimmeNeu; sprechTempo = tempo;
            if (neu) {
                // Gestarteter Dienst: bleibt bestehen, wenn das Fenster geschlossen wird
                try { startService(new Intent(BackgroundGeolocationService.this, BackgroundGeolocationService.class)); } catch (Exception e) { Logger.error("Dienst", e); }
                uhr.removeCallbacks(takt);
                uhr.postDelayed(takt, 1000);
            }
            if (k.stimme) ttsStarten();
            vordergrund();
        }

        void trainingEnde() {
            kern = null;
            pulsAbholen();
            uhr.removeCallbacks(takt);
            vordergrund();
            try { ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIFICATION_ID); } catch (Exception ignore) {}
            stopSelf();
        }
    }
}
