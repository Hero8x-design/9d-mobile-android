package com.limelight.nvstream.http;

import java.io.IOException;
import java.io.StringReader;
import java.text.Normalizer;
import java.util.List;

import org.xmlpull.v1.XmlPullParserException;

/**
 * 9D Remote: the app only works with the Cửu Long Tranh Bá entry that the 9D launcher adds
 * to Sunshine. Every check compares the app's name in the host's own app list, looked up
 * by app id, so a stale cache, a shortcut or an intent cannot start another app.
 */
public final class NineDApp {
    /** Title of the Sunshine app the 9D launcher creates (cmd = launcher --mobile-play) */
    public static final String NAME = "Cửu Long Tranh Bá";

    private NineDApp() {
    }

    /** Same app name, ignoring case and Unicode composition (Vietnamese accents). */
    public static boolean isSameName(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return Normalizer.normalize(a.trim(), Normalizer.Form.NFC)
                .equalsIgnoreCase(Normalizer.normalize(b.trim(), Normalizer.Form.NFC));
    }

    public static boolean isNineDName(String appName) {
        return isSameName(appName, NAME);
    }

    /** First 9D entry of a host app list, or null if the host has none. */
    public static NvApp find(List<NvApp> hostApps) {
        if (hostApps == null) {
            return null;
        }
        for (NvApp app : hostApps) {
            if (isNineDName(app.getAppName())) {
                return app;
            }
        }
        return null;
    }

    /** The host's app with this id if it is a 9D entry, else null. */
    public static NvApp findById(List<NvApp> hostApps, int appId) {
        if (hostApps == null || appId == 0) {
            return null;
        }
        for (NvApp app : hostApps) {
            if (app.getAppId() == appId) {
                return isNineDName(app.getAppName()) ? app : null;
            }
        }
        return null;
    }

    /** Parses a raw host app list (null on null or malformed input). */
    public static List<NvApp> parse(String rawAppList) {
        if (rawAppList == null) {
            return null;
        }
        try {
            return NvHTTP.getAppListByReader(new StringReader(rawAppList));
        } catch (XmlPullParserException | IOException e) {
            e.printStackTrace();
            return null;
        }
    }
}
