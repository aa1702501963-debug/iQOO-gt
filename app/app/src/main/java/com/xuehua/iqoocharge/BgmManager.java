package com.xuehua.iqoocharge;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaPlayer;

/** 旧版脚本背景音乐：循环播放内置 mp3，开关状态本地记住。 */
final class BgmManager {
    private static final String PREF = "iqoo_app";
    private static final String KEY = "iqoo_bgm";

    private final Activity activity;
    private MediaPlayer player;
    private boolean wanted;

    BgmManager(Activity activity) {
        this.activity = activity;
        SharedPreferences sp = activity.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        wanted = !"0".equals(sp.getString(KEY, "1"));
    }

    boolean isOn() {
        return wanted;
    }

    void toggle() {
        wanted = !wanted;
        activity.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putString(KEY, wanted ? "1" : "0").apply();
        if (wanted) play();
        else pause();
    }

    void start() {
        if (wanted) play();
    }

    void resume() {
        if (wanted) play();
    }

    void pause() {
        if (player != null && player.isPlaying()) player.pause();
    }

    void release() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            player.release();
            player = null;
        }
    }

    private void play() {
        try {
            if (player == null) {
                player = MediaPlayer.create(activity, R.raw.iqoo_bgm);
                if (player == null) return;
                player.setLooping(true);
                player.setVolume(0.35f, 0.35f);
            }
            if (!player.isPlaying()) player.start();
        } catch (Exception ignored) {
        }
    }
}
