package com.marib.prayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public class AlarmReceiver extends BroadcastReceiver {

    private static MediaPlayer activePlayer;
    private static TextToSpeech activeTts;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            AlarmScheduler.rescheduleAll(context);
            return;
        }

        if (AlarmScheduler.ACTION_STOP_ALARM.equals(action)) {
            stopCurrentSound(context);
            return;
        }

        if (AlarmScheduler.ACTION_DHIKR.equals(action)) {
            String phrase = getNextDhikrAndAdvance(context);
            AlarmScheduler.scheduleNextDhikr(context);
            PendingResult pr = goAsync();
            handleDhikrAlert(context, phrase, pr);
            return;
        }

        if (AlarmScheduler.ACTION_PRAYER.equals(action)) {
            String prayerName = intent.getStringExtra("prayerName");
            if (prayerName == null) prayerName = "الصلاة";
            int preMinutes = intent.getIntExtra("preMinutes", 0);
            AlarmScheduler.scheduleNextPrayers(context);
            handlePrayerAlert(context, prayerName, preMinutes);
        }
    }

    public static void triggerDhikrNow(Context ctx, String customPhrase) {
        String phrase = (customPhrase != null && !customPhrase.trim().isEmpty())
                ? customPhrase.trim()
                : getNextDhikrAndAdvance(ctx);
        handleDhikrAlert(ctx, phrase, null);
    }

    public static void triggerPrayerNow(Context ctx, String prayerName) {
        handlePrayerAlert(ctx, prayerName != null ? prayerName : "الظهر (تجربة)", 0);
    }

    private static String getNextDhikrAndAdvance(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE);
        String mode = sp.getString("dhikrMode", "rotate5");
        if ("single".equals(mode)) {
            return sp.getString("dhikrPhrase", AlarmScheduler.DHIKR_LIST[0]);
        }
        int idx = sp.getInt("dhikrIdx", 0);
        if (idx < 0 || idx >= AlarmScheduler.DHIKR_LIST.length) idx = 0;
        String phrase = AlarmScheduler.DHIKR_LIST[idx];
        sp.edit().putInt("dhikrIdx", (idx + 1) % AlarmScheduler.DHIKR_LIST.length).apply();
        return phrase;
    }

    private static void handleDhikrAlert(Context ctx, String phrase, PendingResult pr) {
        Context appCtx = ctx.getApplicationContext();
        SharedPreferences sp = appCtx.getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE);
        String appName = sp.getString("appName", "مواقيت الصلاة والأذكار - مأرب");

        showNotification(appCtx, 2001, "ch_dhikr_v1", "أذكار كل 5 دقائق",
                "★ اذكر الله • " + appName, phrase, false);

        PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wl = null;
        if (pm != null) {
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MaribPrayer:DhikrWake");
            wl.acquire(12000L);
        }

        final PowerManager.WakeLock wakeLockRef = wl;
        final AtomicBoolean finished = new AtomicBoolean(false);
        final Runnable cleanup = () -> {
            if (finished.compareAndSet(false, true)) {
                try { if (wakeLockRef != null && wakeLockRef.isHeld()) wakeLockRef.release(); } catch (Exception ignored) {}
                if (pr != null) {
                    try { pr.finish(); } catch (Exception ignored) {}
                }
            }
        };

        new Handler(Looper.getMainLooper()).postDelayed(cleanup, 9500L);
        speakDhikr(appCtx, phrase, cleanup);
    }

    private static void speakDhikr(Context ctx, String phrase, Runnable onDone) {
        try {
            if (activeTts != null) {
                try { activeTts.shutdown(); } catch (Exception ignored) {}
                activeTts = null;
            }

            final TextToSpeech[] holder = new TextToSpeech[1];
            holder[0] = new TextToSpeech(ctx, status -> {
                TextToSpeech tts = holder[0];
                if (tts == null || status != TextToSpeech.SUCCESS) {
                    playShortChime(ctx);
                    onDone.run();
                    return;
                }
                try {
                    tts.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build());
                    tts.setLanguage(new Locale("ar", "SA"));
                    tts.setSpeechRate(0.92f);

                    final String uttId = "dhikr_" + System.currentTimeMillis();
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override public void onStart(String utteranceId) {}
                        @Override public void onDone(String utteranceId) { onDone.run(); }
                        @Override public void onError(String utteranceId) {
                            playShortChime(ctx);
                            onDone.run();
                        }
                    });

                    int res = tts.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, uttId);
                    if (res == TextToSpeech.ERROR) {
                        playShortChime(ctx);
                        onDone.run();
                    }
                } catch (Exception e) {
                    playShortChime(ctx);
                    onDone.run();
                }
            });
            activeTts = holder[0];
        } catch (Exception e) {
            playShortChime(ctx);
            onDone.run();
        }
    }

    private static void playShortChime(Context ctx) {
        try {
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            if (uri != null) {
                MediaPlayer mp = new MediaPlayer();
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
                mp.setDataSource(ctx, uri);
                mp.setOnCompletionListener(MediaPlayer::release);
                mp.prepare();
                mp.start();
            }
        } catch (Exception ignored) {}
    }

    private static void handlePrayerAlert(Context ctx, String prayerName, int preMinutes) {
        Context appCtx = ctx.getApplicationContext();
        stopCurrentSound(appCtx);

        SharedPreferences sp = appCtx.getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE);
        String appName = sp.getString("appName", "مواقيت الصلاة والأذكار - مأرب");

        String title = preMinutes > 0
                ? "۞ اقترب وقت صلاة " + prayerName + " (بعد " + preMinutes + " دقائق)"
                : "۞ حان الآن وقت صلاة " + prayerName;
        String body = appName + " • التوقيت المحلي لمأرب";

        showNotification(appCtx, 2002, "ch_prayer_v1", "منبه الأذان والصلوات", title, body, true);

        try {
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            if (uri != null) {
                MediaPlayer mp = new MediaPlayer();
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
                mp.setDataSource(appCtx, uri);
                mp.setLooping(true);
                mp.prepare();
                mp.start();
                activePlayer = mp;

                new Handler(Looper.getMainLooper()).postDelayed(() -> stopCurrentSound(appCtx), 45000L);
            }
        } catch (Exception ignored) {}
    }

    public static void stopCurrentSound(Context ctx) {
        try {
            if (activePlayer != null) {
                if (activePlayer.isPlaying()) activePlayer.stop();
                activePlayer.release();
                activePlayer = null;
            }
        } catch (Exception ignored) { activePlayer = null; }

        try {
            if (activeTts != null) activeTts.stop();
        } catch (Exception ignored) {}

        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(2002);
        } catch (Exception ignored) {}
    }

    private static void showNotification(Context ctx, int id, String chId, String chName,
                                         String title, String text, boolean withStopButton) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(chId, chName, NotificationManager.IMPORTANCE_HIGH);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ch.enableVibration(true);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }

        Intent openIntent = new Intent(ctx, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                ctx, id, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(ctx, chId)
                : new Notification.Builder(ctx);

        nb.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(openPi)
                .setAutoCancel(!withStopButton);

        if (withStopButton) {
            Intent stopIntent = new Intent(ctx, AlarmReceiver.class);
            stopIntent.setAction(AlarmScheduler.ACTION_STOP_ALARM);
            PendingIntent stopPi = PendingIntent.getBroadcast(
                    ctx, 999, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Action stopAction = new Notification.Action.Builder(
                    Icon.createWithResource(ctx, android.R.drawable.ic_media_pause),
                    "إيقاف المنبه",
                    stopPi).build();
            nb.addAction(stopAction);
            nb.setOngoing(true);
        }

        nm.notify(id, nb.build());
    }
}
