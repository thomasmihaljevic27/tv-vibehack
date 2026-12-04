package com.gathin.tvhome;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

import java.util.Random;

/**
 * Standby mode, from the top menu: the Art screensaver's look (dream_art.xml), but started by hand, a new
 * painting every five minutes instead of every 90 seconds, and the screen kept on until a key is pressed.
 *
 * Staying on takes two things:
 * - FLAG_KEEP_SCREEN_ON, which stops the screensaver and the ordinary display-off timeout.
 * - Google TV's energy saver ("turn off display after ...") is Android's attentive timeout, which ignores
 *   that flag. If the install script granted WRITE_SECURE_SETTINGS, it is switched off while standby is up
 *   and put back on the way out. Without the grant, standby still runs; the energy saver may end it.
 *
 * Like the Art screensaver, choosing it shows paintings even with Background art off on the home screen.
 */
public class StandbyActivity extends Activity {

    private static final long SLIDE_MS = 5L * 60 * 1000;
    private static final long NUDGE_MS = 60_000L;
    /** How far (dp) the clock may wander from its corner, so nothing burns in over hours. */
    private static final float NUDGE_DP = 14f;

    /** Android's attentive timeout (Settings.Secure.ATTENTIVE_TIMEOUT, hidden API); -1 switches it off. */
    private static final String ATTENTIVE = "attentive_timeout";
    /** The user's own value while standby has replaced it; set only between apply and restore. */
    private static final String PREF_SAVED = "standby_saved_attentive";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private ArtSlideshow art;
    private View clock;
    private float density;
    private boolean sawKeyDown;

    private final Runnable nudge = new Runnable() {
        @Override
        public void run() {
            float r = NUDGE_DP * density;
            clock.animate()
                    .translationX((random.nextFloat() * 2 - 1) * r)
                    .translationY((random.nextFloat() * 2 - 1) * r)
                    .setDuration(4000).start();
            handler.postDelayed(this, NUDGE_MS);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.dream_art);
        density = getResources().getDisplayMetrics().density;
        clock = findViewById(R.id.dreamClock);
        View scrim = findViewById(R.id.artScrim);
        art = new ArtSlideshow(this, findViewById(R.id.artLayer), findViewById(R.id.artA), findViewById(R.id.artB),
                scrim, findViewById(R.id.artCaption), SLIDE_MS, true);
        // Same light scrim as ArtDream: only the bottom darkens, under the clock and the title.
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xB3000000, 0x40000000, 0x00000000, 0x00000000}));
    }

    @Override
    protected void onStart() {
        super.onStart();
        holdDisplayOn(this);
        art.requestCaption();
        art.start();
        clock.setAlpha(0f);
        clock.animate().alpha(1f).setDuration(1500).start();
        handler.postDelayed(nudge, NUDGE_MS);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(nudge);
        art.stop();
        restoreDisplayTimeout(this);
        super.onStop();
        // noHistory (manifest) finishes it here: standby is left, never returned to through Back or Recents.
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(nudge);
        art.shutdown();
        super.onDestroy();
    }

    /**
     * Any button wakes it, like the screensaver; volume and mute still just change the volume, and Home and
     * Power are the system's. It leaves on the key's release, not its press: leaving on the press would hand
     * the release to the home screen, where releasing OK opens the focused app.
     */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (isVolumeKey(keyCode)) return super.onKeyDown(keyCode, event);
        sawKeyDown = true;
        return true;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (isVolumeKey(keyCode)) return super.onKeyUp(keyCode, event);
        // Only a press that started here: not the tail of the OK press on the menu row that opened standby.
        if (sawKeyDown) finish();
        return true;
    }

    private static boolean isVolumeKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_VOLUME_MUTE;
    }

    /** Switch off the attentive timeout, remembering the user's value. No-op without the adb grant. */
    private static void holdDisplayOn(Context c) {
        if (!canWriteSecure(c)) return;
        SharedPreferences prefs = prefs(c);
        if (prefs.contains(PREF_SAVED)) return;   // already held (restarted without a clean stop)
        ContentResolver cr = c.getContentResolver();
        String current = Settings.Secure.getString(cr, ATTENTIVE);
        // commit(), not apply(): the saved value must be on disk before the setting changes, so a crash
        // can't leave the energy saver off with nothing to restore it from.
        prefs.edit().putString(PREF_SAVED, current == null ? "" : current).commit();
        try {
            Settings.Secure.putString(cr, ATTENTIVE, "-1");
        } catch (SecurityException e) {
            prefs.edit().remove(PREF_SAVED).apply();
        }
    }

    /**
     * Put the user's attentive timeout back. Also called from MainActivity.onResume, so a standby that died
     * without onStop (crash, force-stop) still leaves the energy saver as it was.
     */
    static void restoreDisplayTimeout(Context c) {
        SharedPreferences prefs = prefs(c);
        if (!prefs.contains(PREF_SAVED)) return;
        String saved = prefs.getString(PREF_SAVED, "");
        try {
            // An empty saved value means the TV never had one: write null, i.e. back to the system default.
            Settings.Secure.putString(c.getContentResolver(), ATTENTIVE, saved.isEmpty() ? null : saved);
        } catch (SecurityException ignored) {
            // grant revoked since; nothing we can do, and nothing was changed by us without it
        }
        prefs.edit().remove(PREF_SAVED).apply();
    }

    private static boolean canWriteSecure(Context c) {
        return c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("standby", Context.MODE_PRIVATE);
    }
}
