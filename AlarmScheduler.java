package com.marib.prayer;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import org.json.JSONObject;
import java.util.Calendar;

public class AlarmScheduler {

    public static final String PREFS = "MaribPrayerPrefs";
    public static final String ACTION_DHIKR = "com.marib.prayer.ACTION_DHIKR";
    public static final String ACTION_PRAYER = "com.marib.prayer.ACTION_PRAYER";
    public static final String ACTION_STOP_ALARM = "com.marib.prayer.ACTION_STOP_ALARM";

    public static final String[] DHIKR_LIST = {
        "سبحان الله",
        "الحمد لله",
        "الله أكبر",
        "اللهم صلِّ وسلم على نبينا محمد",
        "لا إله إلا الله"
    };

    private static final double LAT = 15.4642;
    private static final double LNG = 45.3256;
    private static final double TZ = 3.0;

    public static void saveConfigFromJson(Context ctx, String jsonStr) {
        try {
            JSONObject obj = new JSONObject(jsonStr);
            SharedPreferences.Editor ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
            ed.putString("appName", obj.optString("appName", "مواقيت الصلاة والأذكار - مأرب"));
            ed.putString("method", obj.optString("method", "yemen"));
            ed.putInt("preMinutes", obj.optInt("preMinutes", 0));

            ed.putString("alarmSound", obj.optString("alarmSound", "chime"));
            ed.putString("alarmRepeat", obj.optString("alarmRepeat", "3"));
            ed.putString("customAudioUrlText", obj.optString("customAudioUrlText", ""));

            ed.putBoolean("dhikrEnabled", obj.optBoolean("dhikr5Enabled", true));
            ed.putString("dhikrMode", obj.optString("dhikrMode", "rotate5"));
            ed.putString("dhikrVoiceMode", obj.optString("dhikrVoiceMode", "voice_only"));
            ed.putString("dhikrPhrase", obj.optString("dhikrPhrase", DHIKR_LIST[0]));

            JSONObject off = obj.optJSONObject("offsets");
            if (off != null) {
                ed.putInt("off_fajr", off.optInt("fajr", 0));
                ed.putInt("off_dhuhr", off.optInt("dhuhr", 0));
                ed.putInt("off_asr", off.optInt("asr", 0));
                ed.putInt("off_maghrib", off.optInt("maghrib", 0));
                ed.putInt("off_isha", off.optInt("isha", 0));
            }

            JSONObject al = obj.optJSONObject("alarms");
            if (al != null) {
                ed.putBoolean("alarm_fajr", al.optBoolean("fajr", true));
                ed.putBoolean("alarm_dhuhr", al.optBoolean("dhuhr", true));
                ed.putBoolean("alarm_asr", al.optBoolean("asr", true));
                ed.putBoolean("alarm_maghrib", al.optBoolean("maghrib", true));
                ed.putBoolean("alarm_isha", al.optBoolean("isha", true));
            }
            ed.apply();
        } catch (Exception ignored) {}
        rescheduleAll(ctx);
    }

    public static void rescheduleAll(Context ctx) {
        scheduleNextDhikr(ctx);
        scheduleNextPrayers(ctx);
    }

    public static void scheduleNextDhikr(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean enabled = sp.getBoolean("dhikrEnabled", true);

        Intent intent = new Intent(ctx, AlarmReceiver.class);
        intent.setAction(ACTION_DHIKR);
        PendingIntent pi = PendingIntent.getBroadcast(
                ctx, 300, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        if (!enabled) {
            am.cancel(pi);
            return;
        }
        long triggerAt = System.currentTimeMillis() + (5L * 60L * 1000L);
        scheduleExactSafe(am, triggerAt, pi);
    }

    public static void scheduleNextPrayers(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;

        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String method = sp.getString("method", "yemen");
        int preMinutes = sp.getInt("preMinutes", 0);

        String[] keys = {"fajr", "dhuhr", "asr", "maghrib", "isha"};
        String[] names = {"الفجر", "الظهر", "العصر", "المغرب", "العشاء"};
        int[] offsets = {
            sp.getInt("off_fajr", 0),
            sp.getInt("off_dhuhr", 0),
            sp.getInt("off_asr", 0),
            sp.getInt("off_maghrib", 0),
            sp.getInt("off_isha", 0)
        };
        boolean[] enabled = {
            sp.getBoolean("alarm_fajr", true),
            sp.getBoolean("alarm_dhuhr", true),
            sp.getBoolean("alarm_asr", true),
            sp.getBoolean("alarm_maghrib", true),
            sp.getBoolean("alarm_isha", true)
        };

        long now = System.currentTimeMillis();
        for (int dayOff = 0; dayOff <= 1; dayOff++) {
            Calendar cal = Calendar.getInstance();
            cal.add(Calendar.DAY_OF_YEAR, dayOff);
            long[] times = computeMaribPrayers(cal, method, offsets);

            for (int i = 0; i < 5; i++) {
                int reqCode = (dayOff == 0 ? 101 : 201) + i;
                long triggerAt = times[i] - (preMinutes * 60000L);

                Intent intent = new Intent(ctx, AlarmReceiver.class);
                intent.setAction(ACTION_PRAYER);
                intent.putExtra("prayerName", names[i]);
                intent.putExtra("preMinutes", preMinutes);
                intent.putExtra("prayerKey", keys[i]);
                intent.putExtra("reqCode", reqCode);

                PendingIntent pi = PendingIntent.getBroadcast(
                        ctx, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

                if (enabled[i] && triggerAt > now) {
                    scheduleExactSafe(am, triggerAt, pi);
                } else {
                    am.cancel(pi);
                }
            }
        }
    }

    private static void scheduleExactSafe(AlarmManager am, long triggerMs, PendingIntent pi) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pi);
            }
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pi);
        }
    }

    private static double dsin(double d) { return Math.sin(Math.toRadians(d)); }
    private static double dcos(double d) { return Math.cos(Math.toRadians(d)); }
    private static double dtan(double d) { return Math.tan(Math.toRadians(d)); }
    private static double darcsin(double x) { return Math.toDegrees(Math.asin(x)); }
    private static double darccos(double x) { return Math.toDegrees(Math.acos(x)); }
    private static double darccot(double x) { return Math.toDegrees(Math.atan(1.0 / x)); }
    private static double darctan2(double y, double x) { return Math.toDegrees(Math.atan2(y, x)); }
    private static double fixAngle(double a) { return a - 360.0 * Math.floor(a / 360.0); }
    private static double fixHour(double a) { return a - 24.0 * Math.floor(a / 24.0); }

    private static double julian(int y, int m, int d) {
        if (m <= 2) { y -= 1; m += 12; }
        int A = y / 100;
        int B = 2 - A + (A / 4);
        return Math.floor(365.25 * (y + 4716)) + Math.floor(30.6001 * (m + 1)) + d + B - 1524.5;
    }

    private static double[] sunPosition(double jd) {
        double D = jd - 2451545.0;
        double g = fixAngle(357.529 + 0.98560028 * D);
        double q = fixAngle(280.459 + 0.98564736 * D);
        double L = fixAngle(q + 1.915 * dsin(g) + 0.020 * dsin(2 * g));
        double e = 23.439 - 0.00000036 * D;
        double decl = darcsin(dsin(e) * dsin(L));
        double eqt = q / 15.0 - fixHour(darctan2(dcos(e) * dsin(L), dcos(L)) / 15.0);
        return new double[]{decl, eqt};
    }

    private static double midDay(double jDate, double t) {
        return fixHour(12.0 - sunPosition(jDate + t)[1]);
    }

    private static double sunAngleTime(double jDate, double ang, double t, boolean ccw) {
        double decl = sunPosition(jDate + t)[0];
        double noon = midDay(jDate, t);
        double num = -dsin(ang) - dsin(decl) * dsin(LAT);
        double den = dcos(decl) * dcos(LAT);
        double cosVal = Math.max(-1.0, Math.min(1.0, num / den));
        double diff = (1.0 / 15.0) * darccos(cosVal);
        return noon + (ccw ? -diff : diff);
    }

    private static double asrTime(double jDate, double t) {
        double decl = sunPosition(jDate + t)[0];
        double ang = -darccot(1.0 + dtan(Math.abs(LAT - decl)));
        return sunAngleTime(jDate, ang, t, false);
    }

    private static long[] computeMaribPrayers(Calendar cal, String method, int[] userOff) {
        int y = cal.get(Calendar.YEAR), m = cal.get(Calendar.MONTH) + 1, d = cal.get(Calendar.DAY_OF_MONTH);
        double jDate = julian(y, m, d) - LNG / (15.0 * 24.0);
        double tf = 5.0/24.0, td = 12.0/24.0, ta = 15.0/24.0, tm = 18.0/24.0, ti = 19.0/24.0;
        double fajrAng = "makkah".equals(method) ? 18.5 : 18.0;

        for (int i = 0; i < 2; i++) {
            double f = sunAngleTime(jDate, fajrAng, tf, true);
            double dh = midDay(jDate, td);
            double as = asrTime(jDate, ta);
            double mg = sunAngleTime(jDate, 0.833, tm, false);
            double ish = "makkah".equals(method) ? mg + 1.5 : sunAngleTime(jDate, 17.0, ti, false);
            tf = f/24.0; td = dh/24.0; ta = as/24.0; tm = mg/24.0; ti = ish/24.0;
        }

        int[] base = "yemen".equals(method) ? new int[]{2, 2, 0, 3, 0} : new int[]{0, 0, 0, 0, 0};
        double[] fracs = {tf, td, ta, tm, ti};
        double tzOff = TZ - LNG / 15.0;

        Calendar midnight = (Calendar) cal.clone();
        midnight.set(Calendar.HOUR_OF_DAY, 0);
        midnight.set(Calendar.MINUTE, 0);
        midnight.set(Calendar.SECOND, 0);
        midnight.set(Calendar.MILLISECOND, 0);
        long baseMs = midnight.getTimeInMillis();

        long[] result = new long[5];
        for (int i = 0; i < 5; i++) {
            long mins = Math.round((fracs[i] * 24.0 + tzOff) * 60.0) + base[i] + userOff[i];
            result[i] = baseMs + mins * 60000L;
        }
        return result;
    }
}
