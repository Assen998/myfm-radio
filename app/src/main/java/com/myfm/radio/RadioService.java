package com.myfm.radio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.source.DefaultMediaSourceFactory;

/**
 * 后台播放服务：ExoPlayer 负责解码（MP3/AAC/AAC+/HLS 全支持），
 * 并申请音频焦点——其他 App 播放时自动让出，回避时暂停。
 */
public class RadioService extends Service {

    public interface Callback {
        void onPlaying(String name);
        void onStopped();
        void onError(String msg);
        void onTimerChanged(long remainMs);
    }

    private static volatile Callback callback;

    private ExoPlayer player;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean hasFocus;
    private static String curName = "";

    /** 定时关闭：到点自动停止播放。放在 Service 里保证切后台/息屏继续计时。 */
    private static final Handler TIMER = new Handler(Looper.getMainLooper());
    private static long timerEndAt = 0L;          // 绝对截止时间戳（0=未设置）
    private static Runnable timerTask = null;

    public static long timerRemainMs() {
        if (timerEndAt <= 0) return 0;
        long r = timerEndAt - System.currentTimeMillis();
        return r > 0 ? r : 0;
    }

    public static void setCallback(Callback c) { callback = c; }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this)
                        .setDataSourceFactory(
                                new com.google.android.exoplayer2.upstream.DefaultDataSource.Factory(this)))
                .build();
        // 用命名静态内部类：d8 8.2.2 处理"实例方法内的匿名类(带 this$0 外部引用)"会崩
        player.addListener(new PlaybackListener());
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setOnAudioFocusChangeListener(fc -> {
                    if (fc == AudioManager.AUDIOFOCUS_LOSS) {
                        player.pause();
                    } else if (fc == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        player.pause();
                    } else if (fc == AudioManager.AUDIOFOCUS_GAIN) {
                        player.play();
                    }
                })
                .build();
    }

    /** 播放状态监听（静态命名类，避免 d8 的匿名类 bug）。 */
    private static final class PlaybackListener implements Player.Listener {
        @Override
        public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_READY && callback != null) callback.onPlaying(curName);
            else if (state == Player.STATE_ENDED && callback != null) callback.onStopped();
        }

        @Override
        public void onPlayerError(com.google.android.exoplayer2.PlaybackException e) {
            if (callback != null) callback.onError("播放失败：" + e.getErrorCodeName());
        }
    }

    /** 设置定时关闭（minutes<=0 表示取消）。 */
    private void setTimer(long minutes) {
        cancelTimer();
        if (minutes <= 0) {
            if (callback != null) callback.onTimerChanged(0);
            return;
        }
        timerEndAt = System.currentTimeMillis() + minutes * 60_000L;
        timerTask = new TimerRunnable(this);
        TIMER.post(timerTask);
    }

    /** 定时器任务（命名静态类，避免 d8 的匿名类 bug）。 */
    private static final class TimerRunnable implements Runnable {
        private final RadioService svc;
        TimerRunnable(RadioService svc) { this.svc = svc; }
        @Override
        public void run() {
            if (timerEndAt <= 0) return;
            long remain = timerEndAt - System.currentTimeMillis();
            if (remain <= 0) {
                timerEndAt = 0;
                timerTask = null;
                if (callback != null) callback.onTimerChanged(0);
                svc.stop();                   // 到点停止
                return;
            }
            if (callback != null) callback.onTimerChanged(remain);
            TIMER.postDelayed(this, 1000L);
        }
    }

    private void cancelTimer() {
        if (timerTask != null) TIMER.removeCallbacks(timerTask);
        timerTask = null;
        timerEndAt = 0;
    }

    public static void setTimerFor(Context ctx, long minutes) {
        Intent i = new Intent(ctx, RadioService.class);
        i.setAction(minutes > 0 ? "TIMER" : "CANCEL_TIMER");
        if (minutes > 0) i.putExtra("minutes", minutes);
        ctx.startService(i);
    }

    private void requestFocus() {
        if (audioManager == null) return;
        int r = audioManager.requestAudioFocus(focusRequest);
        hasFocus = (r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
    }

    private void abandonFocus() {
        if (audioManager != null && hasFocus) {
            audioManager.abandonAudioFocusRequest(focusRequest);
            hasFocus = false;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getAction() == null) return START_STICKY;
        switch (intent.getAction()) {
            case "PLAY":
                start(intent.getStringExtra("name"), intent.getStringExtra("url"));
                break;
            case "STOP":
                stop();
                break;
            case "TIMER":
                setTimer(intent.getLongExtra("minutes", 0));
                break;
            case "CANCEL_TIMER":
                cancelTimer();
                break;
        }
        return START_STICKY;
    }

    private void start(String name, String url) {
        if (url == null || url.isEmpty()) return;
        stop();
        curName = name == null ? "电台" : name;
        requestFocus();
        MediaItem item = MediaItem.fromUri(url);
        player.setMediaItem(item);
        player.prepare();
        player.play();
        notifyState();
    }

    private void stop() {
        cancelTimer();
        if (player != null) {
            player.stop();
            player.clearMediaItems();
        }
        abandonFocus();
        stopForeground(true);
        if (callback != null) callback.onStopped();
    }

    private void notifyState() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel(
                    RadioApp.CHANNEL, "电台播放", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            if (nm != null) nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, RadioApp.CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle(curName.isEmpty() ? "我的调频" : curName)
         .setContentText("正在播放")
         .setSmallIcon(android.R.drawable.ic_media_play)
         .setOngoing(true);
        startForeground(1001, b.build());
    }

    public static void play(Context ctx, String name, String url) {
        Intent i = new Intent(ctx, RadioService.class);
        i.setAction("PLAY");
        i.putExtra("name", name);
        i.putExtra("url", url);
        ctx.startService(i);
    }

    public static void stopService(Context ctx) {
        Intent i = new Intent(ctx, RadioService.class);
        i.setAction("STOP");
        ctx.startService(i);
    }

    @Override
    public void onDestroy() {
        cancelTimer();
        if (player != null) player.release();
        abandonFocus();
        super.onDestroy();
    }
}
