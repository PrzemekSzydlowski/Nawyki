package pl.nawyki.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Przypomnienia o nawykach.
 * Strona (index.html) przy każdej zmianie wysyła tu plan: nawyki, godziny, ustawienia
 * i listę nawyków odhaczonych dziś. Tutaj ustawiamy budzik systemowy na najbliższe
 * przypomnienie; gdy zadzwoni, pokazujemy powiadomienie i ustawiamy następny.
 */
public class Reminders {

    static final String CHANNEL = "nawyki";
    private static final String PREFS = "reminders";

    static void save(Context ctx, String json) {
        prefs(ctx).edit().putString("data", json).apply();
        schedule(ctx, System.currentTimeMillis());
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static JSONObject data(Context ctx) {
        try {
            String s = prefs(ctx).getString("data", null);
            return s == null ? null : new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    static String dayKey(Calendar c) {
        return String.format(Locale.US, "%04d-%02d-%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
    }

    /** minuty od północy z "HH:MM", -1 gdy brak */
    private static int minutes(String hhmm) {
        if (hhmm == null || !hhmm.matches("\\d{1,2}:\\d{2}")) return -1;
        String[] p = hhmm.split(":");
        return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
    }

    private static boolean scheduledOn(JSONObject h, Calendar day) {
        JSONArray days = h.optJSONArray("days");
        if (days == null) return false;
        int dow = day.get(Calendar.DAY_OF_WEEK) - 1; // 0 = niedziela, jak w JavaScript
        boolean ok = false;
        for (int i = 0; i < days.length(); i++) if (days.optInt(i, -1) == dow) ok = true;
        return ok && dayKey(day).compareTo(h.optString("created", "0000")) >= 0;
    }

    private static boolean doneToday(JSONObject d, String id, Calendar now) {
        if (!dayKey(now).equals(d.optString("today"))) return false;
        JSONArray done = d.optJSONArray("done");
        if (done == null) return false;
        for (int i = 0; i < done.length(); i++) if (id.equals(done.optString(i))) return true;
        return false;
    }

    /** Ustawia budzik na najbliższe przypomnienie po chwili "after". */
    static void schedule(Context ctx, long after) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        Intent i = new Intent(ctx, AlarmReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 1, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);

        JSONObject d = data(ctx);
        if (d == null) return;
        JSONObject rem = d.optJSONObject("rem");
        if (rem == null) return;
        boolean habOn = rem.optBoolean("on", true);
        boolean eveOn = rem.optBoolean("eveOn", true);
        int eve = minutes(rem.optString("evening", "20:00"));
        JSONArray habits = d.optJSONArray("habits");
        if (habits == null) habits = new JSONArray();

        long best = Long.MAX_VALUE;
        for (int off = 0; off < 8; off++) {
            Calendar day = Calendar.getInstance();
            day.add(Calendar.DAY_OF_MONTH, off);
            List<Integer> times = new ArrayList<>();
            if (habOn) {
                for (int k = 0; k < habits.length(); k++) {
                    JSONObject h = habits.optJSONObject(k);
                    if (h == null || !scheduledOn(h, day)) continue;
                    int m = minutes(h.optString("time"));
                    if (m >= 0) times.add(m);
                }
            }
            if (eveOn && eve >= 0) times.add(eve);
            for (int m : times) {
                Calendar c = (Calendar) day.clone();
                c.set(Calendar.HOUR_OF_DAY, m / 60);
                c.set(Calendar.MINUTE, m % 60);
                c.set(Calendar.SECOND, 0);
                c.set(Calendar.MILLISECOND, 0);
                long t = c.getTimeInMillis();
                if (t > after && t < best) best = t;
            }
            if (best != Long.MAX_VALUE) break;
        }
        if (best == Long.MAX_VALUE) return;

        i.putExtra("at", best);
        pi = PendingIntent.getBroadcast(ctx, 1, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        boolean exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, best, pi);
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, best, pi);
    }

    /** Budzik zadzwonił: pokaż przypomnienia przypadające na tę minutę i ustaw następny. */
    static void fire(Context ctx, long at) {
        JSONObject d = data(ctx);
        if (d != null) {
            Calendar now = Calendar.getInstance();
            Calendar target = Calendar.getInstance();
            if (at > 0) target.setTimeInMillis(at);
            int m = target.get(Calendar.HOUR_OF_DAY) * 60 + target.get(Calendar.MINUTE);
            // jeśli telefon obudził się bardzo późno (np. po kilku godzinach), nie spamuj starymi
            boolean fresh = at <= 0 || Math.abs(now.getTimeInMillis() - at) < 60 * 60 * 1000L;
            JSONObject rem = d.optJSONObject("rem");
            JSONArray habits = d.optJSONArray("habits");
            if (fresh && rem != null && habits != null && dayKey(now).equals(dayKey(target))) {
                if (rem.optBoolean("on", true)) {
                    for (int k = 0; k < habits.length(); k++) {
                        JSONObject h = habits.optJSONObject(k);
                        if (h == null || !scheduledOn(h, now) || minutes(h.optString("time")) != m) continue;
                        String id = h.optString("id");
                        if (doneToday(d, id, now)) continue;
                        String mini = h.optString("mini", "");
                        notify(ctx, 1000 + Math.abs(id.hashCode() % 100000), h.optString("name"),
                                mini.isEmpty() ? "Czas na nawyk. Odhacz go w aplikacji." : "Minimum: " + mini);
                    }
                }
                if (rem.optBoolean("eveOn", true) && minutes(rem.optString("evening", "20:00")) == m) {
                    List<String> left = new ArrayList<>();
                    for (int k = 0; k < habits.length(); k++) {
                        JSONObject h = habits.optJSONObject(k);
                        if (h != null && scheduledOn(h, now) && !doneToday(d, h.optString("id"), now))
                            left.add(h.optString("name"));
                    }
                    if (!left.isEmpty()) {
                        notify(ctx, 999, "Dziś jeszcze nie zrobione (" + left.size() + ")",
                                String.join(", ", left) + ". Zrób chociaż wersję minimum.");
                    }
                }
            }
        }
        schedule(ctx, Math.max(System.currentTimeMillis(), at) + 1000);
    }

    static void createChannel(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Przypomnienia o nawykach",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Przypomnienia o godzinie nawyku i wieczorne podsumowanie");
            ctx.getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
    }

    static void notify(Context ctx, int id, String title, String text) {
        createChannel(ctx);
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setColor(0xFFFF6B35)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        try {
            nm.notify(id, n);
        } catch (SecurityException ignored) {
            // brak zgody na powiadomienia
        }
    }
}
