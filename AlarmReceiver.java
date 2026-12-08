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
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import java.io.File;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public class AlarmReceiver extends BroadcastReceiver {

    private static MediaPlayer activePlayer;
    private static AudioTrack activeTrack;
    private static TextToSpeech activeTts;
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static Runnable pendingAutoStop;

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
            int idx = getNextDhikrIdxAndAdvance(context);
            String phrase = getDhikrPhraseByIdx(context, idx);
            AlarmScheduler.scheduleNextDhikr(context);
            PendingResult pr = goAsync();
            handleDhikrAlert(context, idx, phrase, pr);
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

    public static void triggerDhikrNow(Context ctx, int idx, String customPhrase) {
        int resolvedIdx = idx;
        if (resolvedIdx < 0 || resolvedIdx >= AlarmScheduler.DHIKR_LIST.length) {
            resolvedIdx = getNextDhikrIdxAndAdvance(ctx);
        }
        String phrase = (customPhrase != null && !customPhrase.trim().isEmpty())
                ? customPhrase.trim()
                : AlarmScheduler.DHIKR_LIST[resolvedIdx];
        handleDhikrAlert(ctx, resolvedIdx, phrase, null);
    }

    public static void triggerPrayerNow(Context ctx, String prayerName) {
        handlePrayerAlert(ctx, prayerName != null ? prayerName : "الظهر (تجربة)", 0);
    }

    private static int getNextDhikrIdxAndAdvance(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE);
        String mode = sp.getString("dhikrMode", "rotate5");
        if ("single".equals(mode)) {
            String fixed = sp.getString("dhikrPhrase", AlarmScheduler.DHIKR_LIST[0]);
            for (int i = 0; i < AlarmScheduler.DHIKR_LIST.length; i++) {
                if (AlarmScheduler.DHIKR_LIST[i].equals(fixed)) return i;
            }
            return 0;
        }
        int idx = sp.getInt("dhikrIdx", 0);
        if (idx < 0 || idx >= AlarmScheduler.DHIKR_LIST.length) idx = 0;
        sp.edit().putInt("dhikrIdx", (idx + 1) % AlarmScheduler.DHIKR_LIST.length).apply();
        return idx;
    }

    private static String getDhikrPhraseByIdx(Context ctx, int idx) {
        SharedPreferences sp = ctx.getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE);
        if ("single".equals(sp.getString("dhikrMode", "rotate5"))) {
            return sp.getString("dhikrPhrase", AlarmScheduler.DHIKR_LIST[0]);
        }
        if (idx >= 0 && idx < AlarmScheduler.DHIKR_LIST.length) {
            return AlarmScheduler.DHIKR_LIST[idx];
        }
        return AlarmScheduler.DHIKR_LIST[0];
    }

    private static void handleDhikrAlert(Context ctx, int idx, String phrase, PendingResult pr) {
        Context appCtx = ctx.getApplicationContext();
        SharedPreferences sp = appCtx.getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE);
        String appName = sp.getString("appName", "مواقيت الصلاة والأذكار - مأرب");
        String voiceMode = sp.getString("dhikrVoiceMode", "voice_only");

        showNotification(appCtx, 2001, "ch_dhikr_v1", "أذكار كل 5 دقائق",
                "★ اذكر الله • " + appName, phrase, false);

        PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wl = null;
        if (pm != null) {
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MaribPrayer:DhikrWake");
            wl.acquire(14000L);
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

        mainHandler.postDelayed(cleanup, 12000L);

        if ("chime_only".equals(voiceMode)) {
            playShortChime(appCtx, cleanup);
            return;
        }

        Runnable playVoiceOrCustom = () -> {
            File customFile = new File(appCtx.getFilesDir(), "custom_dhikr_" + idx + ".audio");
            if (customFile.exists() && customFile.length() > 0) {
                playFileAudio(appCtx, customFile, false, "1", cleanup);
            } else {
                speakDhikr(appCtx, phrase, cleanup);
            }
        };

        if ("chime_then_voice".equals(voiceMode)) {
            playShortChime(appCtx, () -> mainHandler.postDelayed(playVoiceOrCustom, 150L));
        } else {
            playVoiceOrCustom.run();
        }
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
                    playShortChime(ctx, onDone);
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
                        @Override public void onError(String utteranceId) { playShortChime(ctx, onDone); }
                    });

                    int res = tts.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, uttId);
                    if (res == TextToSpeech.ERROR) playShortChime(ctx, onDone);
                } catch (Exception e) {
                    playShortChime(ctx, onDone);
                }
            });
            activeTts = holder[0];
        } catch (Exception e) {
            playShortChime(ctx, onDone);
        }
    }

    private static void playShortChime(Context ctx, Runnable onDone) {
        playToneNotes(new double[]{587.33, 880.0}, 0.22, 0.45, 0.68, false, 1, onDone);
    }

    private static void handlePrayerAlert(Context ctx, String prayerName, int preMinutes) {
        Context appCtx = ctx.getApplicationContext();
        stopCurrentSound(appCtx);

        SharedPreferences sp = appCtx.getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE);
        String appName = sp.getString("appName", "مواقيت الصلاة والأذكار - مأرب");
        String alarmSound = sp.getString("alarmSound", "chime");
        String alarmRepeat = sp.getString("alarmRepeat", "3");
        String customUrl = sp.getString("customAudioUrlText", "");

        String title = preMinutes > 0
                ? "۞ اقترب وقت صلاة " + prayerName + " (بعد " + preMinutes + " دقائق)"
                : "۞ حان الآن وقت صلاة " + prayerName;
        String body = appName + " • التوقيت المحلي لمأرب";

        showNotification(appCtx, 2002, "ch_prayer_v1", "منبه الأذان والصلوات", title, body, true);

        if ("custom".equals(alarmSound)) {
            File customFile = new File(appCtx.getFilesDir(), "custom_prayer.audio");
            if (customFile.exists() && customFile.length() > 0) {
                playFileAudio(appCtx, customFile, true, alarmRepeat, null);
                scheduleAutoStop(appCtx, 60000L);
                return;
            }
        }

        if ("url".equals(alarmSound) && customUrl != null && !customUrl.trim().isEmpty()) {
            playUrlAudio(appCtx, customUrl.trim(), alarmRepeat);
            scheduleAutoStop(appCtx, 60000L);
            return;
        }

        if ("system".equals(alarmSound)) {
            playSystemAlarmUri(appCtx, alarmRepeat);
            scheduleAutoStop(appCtx, 45000L);
            return;
        }

        int repCount = "1".equals(alarmRepeat) ? 1 : ("loop".equals(alarmRepeat) ? 0 : 3);
        if ("harmony".equals(alarmSound)) {
            playToneNotes(new double[]{440.0, 554.37, 659.25, 880.0, 1108.73, 880.0}, 0.28, 0.75, 0.65, true, repCount, null);
        } else if ("strong".equals(alarmSound)) {
            playToneNotes(new double[]{880.0, 1046.5, 880.0, 1046.5, 1174.66, 1046.5, 880.0, 1046.5}, 0.24, 0.36, 0.90, true, repCount, null);
        } else if ("double".equals(alarmSound)) {
            playToneNotes(new double[]{659.25, 880.0, 659.25, 880.0}, 0.20, 0.35, 0.80, true, repCount, null);
        } else {
            playToneNotes(new double[]{523.25, 659.25, 783.99, 1046.5, 783.99, 1046.5}, 0.25, 0.60, 0.72, true, repCount, null);
        }
        scheduleAutoStop(appCtx, 45000L);
    }

    private static void scheduleAutoStop(Context ctx, long delayMs) {
        if (pendingAutoStop != null) mainHandler.removeCallbacks(pendingAutoStop);
        pendingAutoStop = () -> stopAudioOnly(ctx);
        mainHandler.postDelayed(pendingAutoStop, delayMs);
    }

    private static void playSystemAlarmUri(Context ctx, String repeatMode) {
        try {
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            if (uri == null) {
                playToneNotes(new double[]{523.25, 659.25, 783.99, 1046.5}, 0.25, 0.6, 0.75, true, 3, null);
                return;
            }
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            mp.setDataSource(ctx, uri);
            mp.setLooping(!"1".equals(repeatMode));
            mp.prepare();
            mp.start();
            activePlayer = mp;
        } catch (Exception e) {
            playToneNotes(new double[]{523.25, 659.25, 783.99, 1046.5}, 0.25, 0.6, 0.75, true, 3, null);
        }
    }

    private static void playFileAudio(Context ctx, File file, boolean isAlarmUsage, String repeatMode, Runnable onDone) {
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(isAlarmUsage ? AudioAttributes.USAGE_ALARM : AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            mp.setDataSource(file.getAbsolutePath());
            if ("loop".equals(repeatMode)) {
                mp.setLooping(true);
            } else {
                final int[] left = {"3".equals(repeatMode) ? 2 : 0};
                mp.setOnCompletionListener(player -> {
                    if (left[0] > 0) {
                        left[0]--;
                        player.seekTo(0);
                        player.start();
                    } else {
                        try { player.release(); } catch (Exception ignored) {}
                        if (activePlayer == player) activePlayer = null;
                        if (onDone != null) onDone.run();
                    }
                });
            }
            mp.setOnErrorListener((player, what, extra) -> {
                try { player.release(); } catch (Exception ignored) {}
                if (activePlayer == player) activePlayer = null;
                if (onDone != null) onDone.run();
                return true;
            });
            mp.prepare();
            mp.start();
            activePlayer = mp;
        } catch (Exception e) {
            if (onDone != null) onDone.run();
        }
    }

    private static void playUrlAudio(Context ctx, String url, String repeatMode) {
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            mp.setDataSource(url);
            if ("loop".equals(repeatMode)) {
                mp.setLooping(true);
            } else {
                final int[] left = {"3".equals(repeatMode) ? 2 : 0};
                mp.setOnCompletionListener(player -> {
                    if (left[0] > 0) {
                        left[0]--;
                        player.seekTo(0);
                        player.start();
                    } else {
                        try { player.release(); } catch (Exception ignored) {}
                        if (activePlayer == player) activePlayer = null;
                    }
                });
            }
            mp.setOnPreparedListener(MediaPlayer::start);
            mp.setOnErrorListener((player, what, extra) -> {
                try { player.release(); } catch (Exception ignored) {}
                if (activePlayer == player) activePlayer = null;
                playToneNotes(new double[]{523.25, 659.25, 783.99, 1046.5}, 0.25, 0.6, 0.75, true, 3, null);
                return true;
            });
            mp.prepareAsync();
            activePlayer = mp;
        } catch (Exception e) {
            playToneNotes(new double[]{523.25, 659.25, 783.99, 1046.5}, 0.25, 0.6, 0.75, true, 3, null);
        }
    }

    private static void playToneNotes(double[] notes, double stepSec, double durSec, double amp,
                                      boolean isAlarmUsage, int repeatCount, Runnable onDone) {
        try {
            stopTrackOnly();
            int sr = 22050;
            double totalSec = (notes.length - 1) * stepSec + durSec + 0.08;
            int numSamples = (int) (sr * totalSec);
            short[] pcm = new short[numSamples];
            for (int i = 0; i < numSamples; i++) {
                double t = (double) i / sr;
                double s = 0;
                for (int n = 0; n < notes.length; n++) {
                    double st = n * stepSec;
                    if (t >= st && t <= st + durSec) {
                        double dt = t - st;
                        double env = Math.min(1.0, dt / 0.02) * Math.exp(-3.8 * dt);
                        s += Math.sin(2.0 * Math.PI * notes[n] * dt) * env;
                    }
                }
                pcm[i] = (short) Math.round(Math.max(-1.0, Math.min(1.0, s * amp)) * 32767);
            }

            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(isAlarmUsage ? AudioAttributes.USAGE_ALARM : AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(pcm.length * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();

            track.write(pcm, 0, pcm.length);
            if (repeatCount != 1) {
                track.setLoopPoints(0, pcm.length, repeatCount <= 0 ? -1 : repeatCount - 1);
            }
            track.play();
            activeTrack = track;

            if (repeatCount > 0) {
                long durMs = (long) (totalSec * repeatCount * 1000L) + 350L;
                mainHandler.postDelayed(() -> {
                    if (activeTrack == track) stopTrackOnly();
                    if (onDone != null) onDone.run();
                }, durMs);
            } else if (onDone != null) {
                onDone.run();
            }
        } catch (Exception e) {
            if (onDone != null) onDone.run();
        }
    }

    private static void stopTrackOnly() {
        try {
            if (activeTrack != null) {
                activeTrack.stop();
                activeTrack.release();
                activeTrack = null;
            }
        } catch (Exception ignored) { activeTrack = null; }
    }

    private static void stopAudioOnly(Context ctx) {
        if (pendingAutoStop != null) {
            mainHandler.removeCallbacks(pendingAutoStop);
            pendingAutoStop = null;
        }
        try {
            if (activePlayer != null) {
                if (activePlayer.isPlaying()) activePlayer.stop();
                activePlayer.release();
                activePlayer = null;
            }
        } catch (Exception ignored) { activePlayer = null; }
        stopTrackOnly();
        try { if (activeTts != null) activeTts.stop(); } catch (Exception ignored) {}
    }

    public static void stopCurrentSound(Context ctx) {
        stopAudioOnly(ctx);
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
                .setAutoCancel(true);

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
        }

        nm.notify(id, nb.build());
    }
}
