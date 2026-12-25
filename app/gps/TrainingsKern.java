package com.equimaps.capacitor_background_geolocation;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Rechnet das laufende Training mit, auch wenn die Oberfläche bei
 * ausgeschaltetem Bildschirm schläft. Gleiche Regeln wie "Bewegung" in
 * index.html – Änderungen bitte immer an beiden Stellen machen.
 * Kein Android-Code hier, damit man die Klasse einzeln testen kann.
 */
class TrainingsKern {
    // Von der Oberfläche übergeben
    String name = "Training";
    boolean gps, tempoAlsKmh, stimme, anzeige = true, autoPause;
    double vmax = 12, gewicht = 80;
    double[][] met = new double[0][];
    long start, run, lt;          // run = 0 bedeutet Pause
    double acc;                    // Millisekunden bis zur letzten Pause
    double still, mvG, nearG, dist;// Sekunden, Sekunden, Sekunden, Meter
    boolean brk;
    double[] last;
    int voDist, voTime;
    boolean voPace, voZeit, voSplit, voKcal;
    int nD, nT;
    boolean voPuls;
    int puls;
    long pulsT;
    boolean pulsDa(long T) { return puls > 0 && T - pulsT < 15000; }
    double segD, segT;

    double gross(long T) { return Math.max(0, (acc + (run > 0 ? T - run : 0)) / 1000.0); }
    boolean steht() { return gps && last != null && nearG - mvG >= 15; }
    double netto(long T) {
        double g = gross(T);
        return Math.max(0, g - still - (autoPause && run > 0 && steht() ? g - mvG : 0));
    }

    static double hav(double[] a, double[] b) {
        double R = 6371000, r = Math.PI / 180, dLa = (b[0] - a[0]) * r, dLo = (b[1] - a[1]) * r;
        double x = Math.pow(Math.sin(dLa / 2), 2)
                + Math.cos(a[0] * r) * Math.cos(b[0] * r) * Math.pow(Math.sin(dLo / 2), 2);
        return 2 * R * Math.asin(Math.sqrt(x));
    }

    /** Ein GPS-Punkt. Gibt true zurück, wenn er zur Strecke zählt. */
    boolean punkt(long T, double lat, double lon, double genau) {
        if (!gps || T <= lt) return false;
        lt = T;
        if (run == 0 || T < run || genau > 35) return false;
        double g = gross(T);
        double[] p = {lat, lon};
        if (last == null || brk) { last = p; mvG = nearG = g; brk = false; return true; }
        double d = hav(last, p);
        boolean st = steht();
        double min = st ? Math.max(8, genau * .6) : Math.max(3, genau * .3);
        if (d < min) { nearG = g; return false; }
        double stand = nearG - mvG, ab = stand >= 15 ? nearG : mvG;
        if (d / Math.max(1, g - ab) > vmax) return false;
        if (stand >= 15 && autoPause) still += stand;
        dist += d; last = p; mvG = nearG = g;
        return true;
    }

    double kcal(long T) {
        double t = netto(T), v = gps && t > 0 ? dist / t * 3.6 : 0;
        return metWert(v) * gewicht * t / 3600;
    }
    double metWert(double v) {
        if (met.length == 0) return 4;
        if (v <= met[0][0]) return met[0][1];
        for (int i = 1; i < met.length; i++) {
            if (v <= met[i][0]) {
                double f = (v - met[i - 1][0]) / (met[i][0] - met[i - 1][0]);
                return met[i - 1][1] + f * (met[i][1] - met[i - 1][1]);
            }
        }
        return met[met.length - 1][1];
    }

    /** Fällige Ansage oder null. */
    String faellig(long T) {
        if (run == 0) return null;
        double t = netto(T);
        boolean zeit = false, strecke = false;
        if (voDist > 0 && gps) {
            int n = (int) Math.floor(dist / voDist);
            if (n > nD) { nD = n; strecke = true; }
        }
        if (voTime > 0) {
            int n = (int) Math.floor(t / (voTime * 60.0));
            if (n > nT) { nT = n; zeit = true; }
        }
        if (!strecke && !zeit) return null;
        List<String> o = new ArrayList<>();
        if (!strecke) o.add(dauer(t) + " unterwegs");
        if (gps) o.add(sStrecke(dist) + (strecke ? " geschafft" : ""));
        if (strecke && voZeit) o.add("Zeit " + dauer(t));
        if (voPace && gps && dist >= 50) o.add((tempoAlsKmh ? "Durchschnitt " : "Durchschnittstempo ") + sTempo(dist, t));
        double dd = dist - segD, dt = t - segT;
        if (voSplit && gps && dd >= 50 && (segD > 0 || segT > 0)) o.add("Letzter Abschnitt " + sTempo(dd, dt));
        if (voKcal) o.add(Math.round(kcal(T)) + " Kilokalorien");
        if (voPuls && pulsDa(T)) o.add("Puls " + puls);
        segD = dist; segT = t;
        if (!stimme) return null;
        StringBuilder b = new StringBuilder();
        for (String s : o) b.append(b.length() > 0 ? ". " : "").append(s);
        return b.append('.').toString();
    }

    String titel() { return name + (run == 0 ? " – Pause" : autoPause && steht() ? " – steht" : ""); }
    String text(long T) {
        double t = netto(T);
        String s = uhr(t);
        if (gps) s += "  ·  " + zahl(dist / 1000, "0.00") + " km  ·  " + kurzTempo(dist, t);
        return s + "  ·  " + Math.round(kcal(T)) + " kcal" + (pulsDa(T) ? "  ·  ♥ " + puls : "");
    }

    static String zahl(double n, String f) {
        return new DecimalFormat(f, new DecimalFormatSymbols(Locale.GERMANY)).format(n);
    }
    static String uhr(double t) {
        long s = Math.round(t), h = s / 3600, m = s % 3600 / 60, x = s % 60;
        return h > 0 ? String.format(Locale.GERMANY, "%d:%02d:%02d", h, m, x) : String.format(Locale.GERMANY, "%02d:%02d", m, x);
    }
    static String dauer(double t) {
        long s = Math.round(t), h = s / 3600, m = s % 3600 / 60, x = s % 60;
        String o = "";
        if (h > 0) o += h + (h == 1 ? " Stunde " : " Stunden ");
        if (m > 0) o += m + (m == 1 ? " Minute " : " Minuten ");
        if (x > 0 || o.isEmpty()) o += x + (x == 1 ? " Sekunde" : " Sekunden");
        return o.trim();
    }
    static String sStrecke(double m) {
        if (m < 1000) return Math.round(m) + " Meter";
        return (m % 1000 < 50 ? zahl(Math.floor(m / 1000), "0") : zahl(m / 1000, "0.##")) + " Kilometer";
    }
    String sTempo(double m, double s) {
        if (s < 1 || m < 1) return "";
        if (tempoAlsKmh) return zahl(m / 1000 / (s / 3600), "0.#") + " Kilometer pro Stunde";
        long p = Math.round(s / (m / 1000));
        return p / 60 + (p / 60 == 1 ? " Minute " : " Minuten ") + (p % 60 > 0 ? p % 60 + " " : "") + "pro Kilometer";
    }
    String kurzTempo(double m, double s) {
        if (tempoAlsKmh) return s < 1 ? "–" : zahl(m / 1000 / (s / 3600), "0.#") + " km/h";
        return m < 20 ? "–" : uhr(s / (m / 1000)) + " /km";
    }
}
