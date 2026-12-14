package com.limelight.utils;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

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

    /** The frame the running session on this PC was opened with, or null if unknown. */
    public static String sessionFrame(Context context, String pcUuid, int appId) {
        if (pcUuid == null) {
            return null;
        }
        String frame = prefs(context).getString(sessionKey(pcUuid, appId), null);
        return isKnown(frame) ? frame : null;
    }

    /** A fresh launch with this frame: remember it for the picker and for resuming. */
    public static void recordLaunch(Context context, String pcUuid, int appId, String frame) {
        if (pcUuid == null || !isKnown(frame)) {
            return;
        }
        SharedPreferences.Editor e = prefs(context).edit();
        e.putString(KEY_LAST + pcUuid, frame);
        // One running 9D session per PC: drop any other app id's leftover
        for (String key : sessionKeysOf(context, pcUuid)) {
            e.remove(key);
        }
        e.putString(sessionKey(pcUuid, appId), frame);
        e.apply();
    }

    /** The game was quit on this PC: the next start asks again. */
    public static void clearSession(Context context, String pcUuid) {
        if (pcUuid == null) {
            return;
        }
        List<String> keys = sessionKeysOf(context, pcUuid);
        if (keys.isEmpty()) {
            return;
        }
        SharedPreferences.Editor e = prefs(context).edit();
        for (String key : keys) {
            e.remove(key);
        }
        e.apply();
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
