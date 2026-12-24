package fr.enzoalastrue.euromillions;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/** Notifications « nouveau tirage » et mémoire du dernier tirage déjà signalé. */
final class Notifs {
    private static final String CHANNEL = "tirages";
    private static final String PREFS = "euromillions";

    /** La clé d'origine est conservée pour EuroMillions ("em"). */
    private static String key(String game) {
        return "em".equals(game) ? "last_draw" : "last_draw_loto";
    }

    private Notifs() {
    }

    static void createChannel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Nouveaux tirages",
                    NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("Prévient quand un nouveau résultat EuroMillions ou Loto est disponible");
            c.getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static synchronized String lastSeen(Context c, String game) {
        return prefs(c).getString(key(game), "");
    }

    /** Enregistre la date (AAAAMMJJ) sans notifier. */
    static synchronized void markSeen(Context c, String game, String date) {
        if (date != null && date.matches("\\d{8}") && date.compareTo(lastSeen(c, game)) > 0) {
            prefs(c).edit().putString(key(game), date).apply();
        }
    }

    /** Notifie seulement si ce tirage est plus récent que le dernier connu. */
    static synchronized void showIfNew(Context c, String game, String date, String title, String body) {
        if (date == null || !date.matches("\\d{8}")) return;
        String last = lastSeen(c, game);
        if (date.compareTo(last) <= 0) return;
        prefs(c).edit().putString(key(game), date).apply();
        if (last.isEmpty()) return; // premier lancement : pas de notification
        show(c, "em".equals(game) ? 1 : 2, title, body);
    }

    private static void show(Context c, int id, String title, String body) {
        createChannel(c);
        Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CHANNEL)
                : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(pi)
                .setAutoCancel(true);
        try {
            c.getSystemService(NotificationManager.class).notify(id, b.build());
        } catch (SecurityException ignored) {
            // notifications refusées par l'utilisateur
        }
    }
}
