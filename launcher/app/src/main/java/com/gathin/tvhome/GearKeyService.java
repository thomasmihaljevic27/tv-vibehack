package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashMap;
import java.util.Map;

/**
 * Keeps the remote's gear and app buttons working once the stock Google TV launcher is disabled.
 *
 * On Google TV remotes the gear sends KEYCODE_NOTIFICATION, which the system turns into "toggle the
 * notification handler panel": Google TV's dashboard, which lives in launcherx. With launcherx disabled
 * nothing answers, and the system only hands that panel to system apps, so this launcher can't simply
 * claim it. An accessibility service may filter key events instead: on the home screen the gear toggles
 * the launcher's top menu, anywhere else it opens the TV's Settings.
 *
 * The app buttons (Netflix, YouTube, Prime Video, Disney+) are routed by the system to launcherx too, so
 * they also go dead with it. device.xml's app_buttons maps their key codes to packages; a press opens
 * that app. A button whose app isn't installed is passed on untouched. The TV button is mapped the same
 * way, to TiviMate: swallowing it here keeps Sony's TV app from switching inputs and waking the cable box.
 *
 * It reads nothing but these keys. Enabled over adb by build-and-install (secure setting
 * enabled_accessibility_services), or in Settings → Accessibility.
 */
public class GearKeyService extends AccessibilityService {

    private final Handler main = new Handler(Looper.getMainLooper());
    /** "code" or "code@scancode" → package, from device.xml's app_buttons. */
    private final Map<String, String> appButtons = new HashMap<>();

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        appButtons.clear();
        for (String entry : getResources().getStringArray(R.array.app_buttons)) {
            int colon = entry.indexOf(':');
            if (colon <= 0) continue;
            String key = entry.substring(0, colon).trim();
            String scan = null;
            int at = key.indexOf('@');
            if (at > 0) {
                scan = key.substring(at + 1).trim();
                key = key.substring(0, at).trim();
            }
            int code = KeyEvent.keyCodeFromString(key);
            if (code == KeyEvent.KEYCODE_UNKNOWN) continue;
            appButtons.put(scan == null ? String.valueOf(code) : code + "@" + scan,
                    entry.substring(colon + 1).trim());
        }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        boolean up = event.getAction() == KeyEvent.ACTION_UP;
        if (code == KeyEvent.KEYCODE_NOTIFICATION || code == KeyEvent.KEYCODE_SETTINGS) {
            // Act on release only, but swallow both halves so nothing else half-handles the press.
            if (up) main.post(this::onGear);
            return true;
        }
        // Some remotes share one key code between buttons (Sony: Disney+ and Prime Video are both
        // VIDEO_APP_8), so an entry with the scan code wins over one without.
        String pkg = appButtons.get(code + "@" + event.getScanCode());
        if (pkg == null) pkg = appButtons.get(String.valueOf(code));
        if (pkg != null) {
            Intent app = launchIntent(pkg);
            if (app == null) return false;
            if (up) main.post(() -> open(app));
            return true;
        }
        return false;
    }

    private void onGear() {
        MainActivity home = MainActivity.inFront();
        if (home != null) {
            home.toggleTopMenu();
            return;
        }
        open(new Intent(Settings.ACTION_SETTINGS));
    }

    private Intent launchIntent(String pkg) {
        PackageManager pm = getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        return i != null ? i : pm.getLaunchIntentForPackage(pkg);
    }

    private void open(Intent intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException ignored) {
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Key filtering only; no events are requested.
    }

    @Override
    public void onInterrupt() {
    }
}
