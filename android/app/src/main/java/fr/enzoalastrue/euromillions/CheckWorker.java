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

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

/** Vérifie en arrière-plan si un nouveau tirage est publié, et envoie une notification. */
public class CheckWorker extends Worker {
    static final String SRC =
            "https://raw.githubusercontent.com/dev-baris/lottery-archive/main/eu/euromillions/results.csv";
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

    /** Date (AAAAMMJJ) du dernier mardi ou vendredi passé, heure de Paris. */
    static String lastDrawDay() {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Europe/Paris"));
        if (cal.get(Calendar.HOUR_OF_DAY) < 21) cal.add(Calendar.DAY_OF_MONTH, -1);
        while (cal.get(Calendar.DAY_OF_WEEK) != Calendar.TUESDAY && cal.get(Calendar.DAY_OF_WEEK) != Calendar.FRIDAY) {
            cal.add(Calendar.DAY_OF_MONTH, -1);
        }
        return String.format(java.util.Locale.ROOT, "%04d%02d%02d",
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        // Rien à chercher si le dernier tirage attendu est déjà connu : économise les données.
        if (lastDrawDay().compareTo(Notifs.lastSeen(c)) <= 0) return Result.success();
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(SRC).openConnection();
            con.setConnectTimeout(15000);
            con.setReadTimeout(20000);
            con.setUseCaches(false);
            if (con.getResponseCode() != 200) return Result.success();
            String last = null;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(con.getInputStream(), StandardCharsets.UTF_8))) {
                for (String l; (l = r.readLine()) != null; ) {
                    l = l.trim();
                    if (l.matches(LINE)) last = l;
                }
            }
            if (last == null) return Result.success();
            String[] a = last.split(",");
            String date = a[0].replace("-", "");
            String[] p = a[0].split("-");
            String title = "Résultat EuroMillions du " + Integer.parseInt(p[2]) + "/" + p[1] + "/" + p[0];
            String body = a[1] + " - " + a[2] + " - " + a[3] + " - " + a[4] + " - " + a[5] + "   ★ " + a[6] + " - " + a[7];
            Notifs.showIfNew(c, date, title, body);
        } catch (Exception e) {
            // réseau indisponible : nouvel essai au prochain passage
        } finally {
            if (con != null) con.disconnect();
        }
        return Result.success();
    }
}
