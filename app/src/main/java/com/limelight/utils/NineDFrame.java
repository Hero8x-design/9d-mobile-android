package com.limelight.utils;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import com.limelight.LimeLog;
import com.limelight.preferences.PreferenceConfiguration;

import java.util.ArrayList;
import java.util.List;

/**
 * 9D Remote: the game frame chosen before a launch (launcher contract
 * 9D-build\tools\launcher\MOBILE-FRAME.md).
 *
 * A frame is "fit" (the PC draws the game in the phone's shape and the phone crops a 16:9
 * stream to fill) or an exact client size "WxH" (the stream is exactly W x H and the phone
 * shows it whole with black bars). It travels to {@link com.limelight.Game} in the intent
 * extra {@link #EXTRA}; no extra means "unknown" (a resumed session started elsewhere).
 */
public final class NineDFrame {
    /** Intent extra for Game: {@link #FIT} or "WxH". Missing = unknown frame. */
    public static final String EXTRA = "online.ninedragons.Frame";
    public static final String FIT = "fit";

    /**
     * Client sizes of the game (ND_ScreenMode.cpp g_NDWindowSizes / BuildList, minimum
     * 1024x720), cut off at 1920x1080. Must stay in step with the iOS app.
     */
    public static final int[][] SIZES = {
            {1024, 768},
            {1280, 720},
            {1280, 800},
            {1280, 1024},
            {1366, 768},
            {1440, 900},
            {1600, 900},
            {1680, 1050},
            {1920, 1080},
    };

    // Same range the launcher accepts for an exact frame
    private static final int MIN_W = 1024, MAX_W = 7680;
    private static final int MIN_H = 720, MAX_H = 4320;

    private static final String PREFS = "NineDFrame";
    // + PC uuid: what the picker offers first next time
    private static final String KEY_LAST = "last_";
    // + PC uuid + "_" + app id: the frame the running session was opened with (for resume)
    private static final String KEY_SESSION = "session_";
    // + PC uuid: when this app last saw that session alive (wall clock ms, see markSeen)
    private static final String KEY_SEEN = "seen_";

    /**
     * A stored "fit" is only trusted while this app has seen the session alive without a gap
     * longer than this since it opened it (the launch, the stream itself, then the PC polls
     * every 1.5 s while the app is open). Over the gap the PC may have ended the game and
     * another device may have opened a new session with an exact frame; resuming that as "fit"
     * would crop it, so it is treated as unknown (shown whole, never cropped).
     */
    private static final long SEEN_GAP_MS = 60 * 1000;
    // Polls refresh the seen time at most this often (no disk write every 1.5 s)
    private static final long SEEN_WRITE_MS = 10 * 1000;
    // + PC uuid: when this app last launched the game there (wall clock ms)
    private static final String KEY_LAUNCH = "launch_";
    // Right after a launch the PC may still report nothing running (a poll already in flight,
    // the launcher still starting): such answers do not forget the frame just chosen
    private static final long LAUNCH_GRACE_MS = 30 * 1000;

    private NineDFrame() {
    }

    public static String format(int width, int height) {
        return width + "x" + height;
    }

    /** {width, height} of a "WxH" frame in the accepted range, null for fit / unknown / bad. */
    public static int[] parseSize(String frame) {
        if (frame == null) {
            return null;
        }
        int x = frame.indexOf('x');
        if (x <= 0 || x == frame.length() - 1) {
            return null;
        }
        int w, h;
        try {
            w = Integer.parseInt(frame.substring(0, x));
            h = Integer.parseInt(frame.substring(x + 1));
        } catch (NumberFormatException e) {
            return null;
        }
        if (w < MIN_W || w > MAX_W || h < MIN_H || h > MAX_H || w <= h) {
            return null;
        }
        return new int[] {w, h};
    }

    public static boolean isKnown(String frame) {
        return FIT.equals(frame) || parseSize(frame) != null;
    }

    /** round(1000 * W / H), what the launcher reads from gcmap bits 16..29. */
    public static int aspectMilli(int width, int height) {
        return Math.round(1000f * width / height);
    }

    /** "16:9", "16:10", "4:3", "5:4" (1366x768 counts as 16:9), else the reduced fraction. */
    public static String ratioLabel(int width, int height) {
        final int[][] known = {{16, 9}, {16, 10}, {4, 3}, {5, 4}, {21, 9}};
        for (int[] r : known) {
            // Within 1%: |w*rh - h*rw| <= 1% of h*rw
            long diff = Math.abs((long) width * r[1] - (long) height * r[0]);
            if (diff * 100 <= (long) height * r[0]) {
                return r[0] + ":" + r[1];
            }
        }
        int g = gcd(width, height);
        return (width / g) + ":" + (height / g);
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            int t = a % b;
            a = b;
            b = t;
        }
        return a;
    }

    /**
     * Bitrate for an exact frame: the 1080p rate scaled by the pixel count, never below the
     * 720p rate at the same FPS (MOBILE-FRAME.md 3.1).
     */
    public static int bitrateKbps(int width, int height, int fps) {
        String fpsString = Integer.toString(fps);
        int rate1080 = PreferenceConfiguration.getDefaultBitrate("1920x1080", fpsString);
        int rate720 = PreferenceConfiguration.getDefaultBitrate("1280x720", fpsString);
        long scaled = Math.round((double) rate1080 * width * height / (1920.0 * 1080.0));
        return (int) Math.max(rate720, scaled);
    }

    // ------------------------------------------------------------------ stored choices

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String sessionKey(String pcUuid, int appId) {
        return KEY_SESSION + pcUuid + "_" + appId;
    }

    /** The picker's last choice for this PC (fit when nothing was chosen yet). */
    public static String lastChoice(Context context, String pcUuid) {
        if (pcUuid == null) {
            return FIT;
        }
        String frame = prefs(context).getString(KEY_LAST + pcUuid, FIT);
        return isKnown(frame) ? frame : FIT;
    }

    /**
     * The frame the running session on this PC was opened with, or null if unknown. A "fit"
     * this app has not seen alive without a gap (see {@link #SEEN_GAP_MS}) counts as unknown:
     * an exact frame is never cropped whatever the session really is, a stale "fit" could be.
     */
    public static synchronized String sessionFrame(Context context, String pcUuid, int appId) {
        if (pcUuid == null) {
            return null;
        }
        SharedPreferences p = prefs(context);
        String frame = p.getString(sessionKey(pcUuid, appId), null);
        if (!isKnown(frame)) {
            return null;
        }
        if (FIT.equals(frame) && !seenRecently(p, pcUuid, System.currentTimeMillis())) {
            LimeLog.info("9D frame: stored fit for " + pcUuid + " not seen alive lately, resuming as unknown");
            return null;
        }
        return frame;
    }

    /** A fresh launch with this frame: remember it for the picker and for resuming. */
    public static synchronized void recordLaunch(Context context, String pcUuid, int appId, String frame) {
        if (pcUuid == null || !isKnown(frame)) {
            return;
        }
        SharedPreferences.Editor e = prefs(context).edit();
        e.putString(KEY_LAST + pcUuid, frame);
        // One running 9D session per PC: drop any other app id's leftover
        for (String key : sessionKeysOf(context, pcUuid)) {
            e.remove(key);
        }
        long now = System.currentTimeMillis();
        e.putString(sessionKey(pcUuid, appId), frame);
        e.putLong(KEY_SEEN + pcUuid, now);
        e.putLong(KEY_LAUNCH + pcUuid, now);
        e.apply();
    }

    /** The game was quit on this PC (or is no longer running): the next start asks again. */
    public static synchronized void clearSession(Context context, String pcUuid) {
        if (pcUuid == null) {
            return;
        }
        List<String> keys = sessionKeysOf(context, pcUuid);
        SharedPreferences p = prefs(context);
        if (keys.isEmpty() && !p.contains(KEY_SEEN + pcUuid) && !p.contains(KEY_LAUNCH + pcUuid)) {
            return;
        }
        SharedPreferences.Editor e = p.edit();
        for (String key : keys) {
            e.remove(key);
        }
        e.remove(KEY_SEEN + pcUuid);
        e.remove(KEY_LAUNCH + pcUuid);
        e.apply();
    }

    /**
     * This app's own stream of the session just ended normally (the user left it, it went to
     * the background): the session was alive until now.
     */
    public static synchronized void markSeen(Context context, String pcUuid, int appId) {
        if (pcUuid == null) {
            return;
        }
        SharedPreferences p = prefs(context);
        if (p.contains(sessionKey(pcUuid, appId))) {
            p.edit().putLong(KEY_SEEN + pcUuid, System.currentTimeMillis()).apply();
        }
    }

    /**
     * A fresh poll of a paired, online PC (ComputerManagerService, every 1.5 s while the app
     * is open): forgets the stored frame when the PC no longer runs that session's app, and
     * keeps the seen chain going when it does. A chain with a gap drops a stored "fit".
     */
    public static synchronized void observeRunning(Context context, String pcUuid, int runningAppId) {
        if (pcUuid == null) {
            return;
        }
        List<String> keys = sessionKeysOf(context, pcUuid);
        if (keys.isEmpty()) {
            return;
        }
        SharedPreferences p = prefs(context);
        String ownKey = sessionKey(pcUuid, runningAppId);
        long now = System.currentTimeMillis();
        if (runningAppId == 0 || !keys.contains(ownKey)) {
            long launched = p.getLong(KEY_LAUNCH + pcUuid, 0);
            if (launched > 0 && now >= launched && now - launched < LAUNCH_GRACE_MS) {
                // Our own launch is still on its way
                return;
            }
            LimeLog.info("9D frame: " + pcUuid + " runs app " + runningAppId +
                    ", not the stored session: forgetting its frame");
            clearSession(context, pcUuid);
            return;
        }

        if (!seenRecently(p, pcUuid, now)) {
            if (FIT.equals(p.getString(ownKey, null))) {
                // Maybe not the session this app opened any more: unknown is safe for both kinds
                LimeLog.info("9D frame: gap in seeing the session on " + pcUuid + ", stored fit dropped");
                clearSession(context, pcUuid);
                return;
            }
            // An exact frame is never cropped, keep it and start a new chain
            p.edit().putLong(KEY_SEEN + pcUuid, now).apply();
            return;
        }
        if (now - p.getLong(KEY_SEEN + pcUuid, 0) >= SEEN_WRITE_MS) {
            p.edit().putLong(KEY_SEEN + pcUuid, now).apply();
        }
    }

    private static boolean seenRecently(SharedPreferences p, String pcUuid, long now) {
        long seen = p.getLong(KEY_SEEN + pcUuid, 0);
        // No time stored (older app version) or the clock went back: not trusted
        return seen > 0 && now >= seen && now - seen <= SEEN_GAP_MS;
    }

    private static List<String> sessionKeysOf(Context context, String pcUuid) {
        List<String> keys = new ArrayList<>();
        String prefix = KEY_SESSION + pcUuid + "_";
        for (String key : prefs(context).getAll().keySet()) {
            if (key.startsWith(prefix)) {
                keys.add(key);
            }
        }
        return keys;
    }

    /** Resume path: the stored frame of the session goes into the intent (none = unknown). */
    public static void putResumeFrame(Context context, Intent intent, String pcUuid, int appId) {
        String frame = sessionFrame(context, pcUuid, appId);
        if (frame != null) {
            intent.putExtra(EXTRA, frame);
        }
        else {
            intent.removeExtra(EXTRA);
        }
    }

    /** Fresh launch path: the picked frame goes into the intent and is remembered. */
    public static void putChosenFrame(Context context, Intent intent, String pcUuid, int appId, String frame) {
        if (!isKnown(frame)) {
            frame = FIT;
        }
        intent.putExtra(EXTRA, frame);
        recordLaunch(context, pcUuid, appId, frame);
    }
}
