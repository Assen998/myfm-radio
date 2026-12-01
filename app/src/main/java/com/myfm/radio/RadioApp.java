package com.myfm.radio;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;

/** 创建通知渠道（后台播放用）。 */
public class RadioApp extends Application {
    public static final String CHANNEL = "myfm_playback";

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL, "电台播放", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("正在播放的电台");
            ch.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }
}
