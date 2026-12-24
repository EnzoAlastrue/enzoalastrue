package fr.enzoalastrue.euromillions;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

/** Vérifie en arrière-plan si un nouveau tirage est publié, et envoie une notification. */
public class CheckWorker extends Worker {
    private static final String GH = "https://raw.githubusercontent.com/";
    private static final String EM = GH + "dev-baris/lottery-archive/main/eu/euromillions/results.csv";
    private static final String LOTO = GH + "Djice21-dev/loto-fdj/main/docs/data/draws.json";
    private static final String SPECIAUX = GH + "airfilmstudio-collab/lotolabo/main/data.json";
    /** Grand Loto annoncés (hors lundi, mercredi, samedi) : à garder identique à PLAN dans template.html. */
    private static final String[] GRAND_LOTO = {"20261225"};
    private static final String LINE = "\\d{4}-\\d{2}-\\d{2}(,\\d{1,2}){7}";

    public CheckWorker(@NonNull Context c, @NonNull WorkerParameters p) {
        super(c, p);
    }

    static void schedule(Context c) {
        PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(CheckWorker.class, 30, TimeUnit.MINUTES)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build();
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("check-draws", ExistingPeriodicWorkPolicy.KEEP, req);
    }

    private static Calendar paris() {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Europe/Paris"));
        if (cal.get(Calendar.HOUR_OF_DAY) < 21) cal.add(Calendar.DAY_OF_MONTH, -1);
        return cal;
    }

    private static String ymd(Calendar cal) {
        return String.format(Locale.ROOT, "%04d%02d%02d",
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    /** Date (AAAAMMJJ) du dernier de ces jours de tirage déjà passé, heure de Paris. */
    private static String lastDrawDay(Integer... days) {
        Calendar cal = paris();
        while (!Arrays.asList(days).contains(cal.get(Calendar.DAY_OF_WEEK))) cal.add(Calendar.DAY_OF_MONTH, -1);
        return ymd(cal);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        // Rien n'est téléchargé quand le dernier tirage attendu est déjà connu.
        // Chaque jeu est vérifié à part : une source en panne ne bloque pas les autres.
        try {
            if (lastDrawDay(Calendar.TUESDAY, Calendar.FRIDAY).compareTo(Notifs.lastSeen(c, "em")) > 0) euroMillions(c);
        } catch (Exception e) {
            // nouvel essai au prochain passage
        }
        try {
            String seen = Notifs.lastSeen(c, "loto"), today = ymd(paris());
            for (String d : GRAND_LOTO) {
                if (d.compareTo(today) <= 0 && d.compareTo(seen) > 0) {
                    grandLoto(c, d);
                    break;
                }
            }
        } catch (Exception e) {
            // nouvel essai au prochain passage
        }
        try {
            if (lastDrawDay(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.SATURDAY)
                    .compareTo(Notifs.lastSeen(c, "loto")) > 0) loto(c);
        } catch (Exception e) {
            // nouvel essai au prochain passage
        }
        return Result.success();
    }

    private static void euroMillions(Context c) throws Exception {
        String last = null;
        for (String l : get(EM).split("\\r?\\n")) if (l.trim().matches(LINE)) last = l.trim();
        if (last == null) return;
        String[] a = last.split(",");
        show(c, "em", "EuroMillions", a[0], a[1] + " - " + a[2] + " - " + a[3] + " - " + a[4] + " - " + a[5]
                + "   ★ " + a[6] + " - " + a[7]);
    }

    private static void loto(Context c) throws Exception {
        JSONArray all = new JSONArray(get(LOTO));
        JSONObject r = all.getJSONObject(all.length() - 1);
        show(c, "loto", "Loto", r.getString("date"), numbers(r.getJSONArray("boules")) + "   Chance " + r.getInt("chance"));
    }

    private static void grandLoto(Context c, String day) throws Exception {
        JSONArray all = new JSONObject(get(SPECIAUX)).getJSONObject("FAM").getJSONArray("spec");
        for (int i = all.length() - 1; i >= 0; i--) {
            JSONArray r = all.getJSONArray(i);
            if (r.getString(0).replace("-", "").equals(day)) {
                show(c, "loto", "Grand Loto", r.getString(0), numbers(r.getJSONArray(1)) + "   Chance " + r.getInt(2));
                return;
            }
        }
    }

    private static String numbers(JSONArray a) throws Exception {
        int[] n = new int[a.length()];
        for (int i = 0; i < n.length; i++) n[i] = a.getInt(i);
        Arrays.sort(n);
        StringBuilder s = new StringBuilder();
        for (int x : n) s.append(s.length() == 0 ? "" : " - ").append(x);
        return s.toString();
    }

    private static void show(Context c, String game, String name, String date, String body) {
        String[] p = date.split("-");
        Notifs.showIfNew(c, game, date.replace("-", ""),
                "Résultat " + name + " du " + Integer.parseInt(p[2]) + "/" + p[1] + "/" + p[0], body);
    }

    private static String get(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        try {
            con.setConnectTimeout(15000);
            con.setReadTimeout(20000);
            con.setUseCaches(false);
            if (con.getResponseCode() != 200) throw new java.io.IOException("HTTP " + con.getResponseCode());
            StringBuilder s = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(con.getInputStream(), StandardCharsets.UTF_8))) {
                for (String l; (l = r.readLine()) != null; ) s.append(l).append('\n');
            }
            return s.toString();
        } finally {
            con.disconnect();
        }
    }
}
