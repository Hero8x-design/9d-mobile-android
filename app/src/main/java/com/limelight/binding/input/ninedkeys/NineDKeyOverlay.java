package com.limelight.binding.input.ninedkeys;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.nvstream.input.KeyboardPacket;
import com.limelight.nvstream.input.MouseButtonPacket;
import com.limelight.preferences.PreferenceConfiguration;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 9D Mobile: manager of the on-screen 9D keys shown over the stream.
 * Everything here runs on the UI thread.
 */
public class NineDKeyOverlay {
    /** SharedPreferences file of the key layout (cleared by the "reset" setting) */
    public static final String PREFS = "OSC_9D";
    private static final String PREF_MENU_OPEN = "menu_open";
    /** Default layout version the saved places were made with (missing = 1) */
    private static final String PREF_LAYOUT_VERSION = "layout_version";

    /** A key tap shorter than this is stretched so the game sees it */
    private static final long MIN_HOLD_MS = 70;
    /** Holding Ctrl this long locks it until it is tapped again */
    private static final long CTRL_LOCK_MS = 600;
    private static final int VK_LSHIFT = 0xA0;

    private final Context context;
    private final FrameLayout parent;
    private final NineDKeySink sink;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private int opacity;

    private final List<NineDKeyView> views = new ArrayList<>();
    private ViewTreeObserver.OnGlobalLayoutListener pendingLayoutListener;

    private boolean shown;
    private boolean menuOpen;
    private boolean destroyed;

    // Edit mode
    /** Smallest / largest key diameter in edit mode, as a fraction of the overlay height */
    private static final float MIN_EDIT_SIZE = 0.06f;
    private static final float MAX_EDIT_SIZE = 0.30f;
    private final int touchSlop;
    private boolean editing;
    private LinearLayout editBar;
    private NineDKeyView editTarget;
    private float editStartRawX, editStartRawY;
    private int editStartLeft, editStartTop, editStartSize;
    private boolean editMoved, editResizing;

    /** Overlay size the current key views were built for (0 = none yet) */
    private int builtW, builtH;
    /** Display cutout (notch / camera hole) insets the default places were fitted into */
    private final Rect builtSafe = new Rect();

    // PC "Switch client" screen (MOBILE-CLIENT-SWITCH.md): the keys are hidden while it is open
    /** The switch screen is (believed to be) open: only Client + "Hiện phím" are shown */
    private boolean chooserMode;
    private TextView showKeysPill;
    /** The launcher closes its switch screen after 60 s without a tap; a little later here */
    private static final long CHOOSER_TIMEOUT_MS = 61000;
    /** After a tap on the stream: the launcher acts on the button up, then the keys come back */
    private static final long CHOOSER_TAP_SHOW_DELAY_MS = 300;
    /** A press longer than this is not a tap (long press = right click in the touch input) */
    private static final long CHOOSER_TAP_MAX_MS = 1000;
    private boolean chooserTapCandidate;
    private long chooserTapDownTime;
    private float chooserTapX, chooserTapY;
    /** The keys are shown again but the PC's switch screen may still be open (until this
     *  uptime ms, 0 = sure it is closed): the next Client press does not hide the keys */
    private long chooserMaybeOpenUntil;
    /** Keys shown with a "Hide keys" pill: a Client press while the app was not sure */
    private boolean hideKeysOffer;
    /** Where a completed tap fell on the PC's switch screen (MobileChooseLayoutGet) */
    private static final int CHOOSER_HIT_NONE = 0;
    /** The left card (a client) or "Quay lại": the launcher closes its screen at once */
    private static final int CHOOSER_HIT_CLOSES = 1;
    /** The right card: another client (closes) or "Mở thêm client", which may keep the screen
     *  open for a long time (update first) or for good (an error line, 2 games already) */
    private static final int CHOOSER_HIT_MAYBE = 2;
    private final Runnable chooserExitRunnable = new Runnable() {
        @Override
        public void run() {
            // The launcher's 60 s without a tap: its screen is closed
            exitChooserMode(false);
        }
    };
    private final Runnable chooserTapShowRunnable = new Runnable() {
        @Override
        public void run() {
            exitChooserMode(chooserTapMaybe);
        }
    };
    private boolean chooserTapMaybe;
    private final Runnable hideKeysOfferEndRunnable = new Runnable() {
        @Override
        public void run() {
            endHideKeysOffer();
        }
    };
    /** Rebuilds the keys once the overlay has really been laid out at a new size */
    private final View.OnLayoutChangeListener parentLayoutListener;
    private final Runnable relayoutRunnable;

    // Input state
    private final Set<Integer> heldVks = new LinkedHashSet<>();
    /** Delayed KEY_UP of a short tap, by VK (at most one per VK) */
    private final Map<Integer, Runnable> pendingKeyUps = new HashMap<>();
    /**
     * Latched modifiers that are lifted on the PC while certain overlay keys are down,
     * by the VK that needed it. Alt is only meant for Alt + stream click: an overlay key
     * must never become Alt+Tab, Alt+Space, Alt+Esc, Alt+Enter... (nor Ctrl+Esc).
     */
    private final Map<Integer, Byte> suspendedFor = new HashMap<>();
    /** Latched modifiers that are currently up on the PC because of {@link #suspendedFor} */
    private byte suspendedMods;
    private byte latchedMods;
    private boolean ctrlLocked;
    /** A key was pressed while a one-shot Ctrl was latched; release Ctrl after that key */
    private boolean ctrlOneShotUsed;

    public NineDKeyOverlay(Context ctx, FrameLayout parent, NineDKeySink sink, int opacity) {
        this.context = ctx;
        this.parent = parent;
        this.sink = sink;
        this.opacity = opacity;
        this.prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.menuOpen = prefs.getBoolean(PREF_MENU_OPEN, false);
        this.touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        migrateLayout();

        // onConfigurationChanged (PiP exit, split screen, fold/unfold, DeX resize) runs
        // before the overlay is laid out at the new size, so refreshLayout() may still see
        // the old size. Rebuild again once the real new size is known.
        this.relayoutRunnable = new Runnable() {
            @Override
            public void run() {
                int w = parent.getWidth(), h = parent.getHeight();
                if (!destroyed && w > 0 && h > 0 && (w != builtW || h != builtH)) {
                    refreshLayout();
                }
            }
        };
        this.parentLayoutListener = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                int w = right - left, h = bottom - top;
                if (!destroyed && w > 0 && h > 0 && (w != builtW || h != builtH)) {
                    // Not inside the layout pass: adding views there would re-request layout
                    handler.removeCallbacks(relayoutRunnable);
                    handler.post(relayoutRunnable);
                }
            }
        };
        parent.addOnLayoutChangeListener(parentLayoutListener);
    }

    // ------------------------------------------------------------------ layout

    /** (Re)builds all key views for the current parent size. */
    public void refreshLayout() {
        if (editing) {
            // Keep what the user has moved so far
            savePositions();
        }
        rebuild();
    }

    private void rebuild() {
        if (destroyed) {
            return;
        }
        // Views are about to be replaced: never leave a key down on the PC
        releaseAll();
        removeViews();

        final int w = parent.getWidth();
        final int h = parent.getHeight();
        if (w <= 0 || h <= 0) {
            // Not laid out yet: build after the first layout pass
            waitForLayout();
            return;
        }
        builtW = w;
        builtH = h;
        // Default places are fitted into the part of the screen that no notch / camera hole
        // covers (the window may draw under it); saved places are where the user put them
        Rect safe = readSafeInsets(w, h);
        builtSafe.set(safe);
        int safeW = Math.max(1, w - safe.left - safe.right);
        int safeH = Math.max(1, h - safe.top - safe.bottom);

        List<NineDKeySpec> specs = NineDKeyDefaults.create(safeW / (float) safeH);
        for (NineDKeySpec spec : specs) {
            NineDKeyView view = new NineDKeyView(context, this, spec);
            view.setOpacity(opacity);

            int size, left, top;
            float[] saved = loadPosition(spec.id);
            if (saved != null) {
                // Saved place: fractions of the whole overlay
                size = clamp(Math.round(saved[2] * h), 1, Math.min(w, h));
                left = Math.round(saved[0] * w);
                top = Math.round(saved[1] * h);
            }
            else {
                // Default place: fractions of the safe area (same as the whole overlay when
                // nothing is cut out)
                size = clamp(Math.round(spec.size * safeH), 1, Math.min(safeW, safeH));
                left = safe.left + Math.round(spec.x * safeW);
                top = safe.top + Math.round(spec.y * safeH);
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
            lp.leftMargin = clamp(left, 0, w - size);
            lp.topMargin = clamp(top, 0, h - size);
            parent.addView(view, lp);
            views.add(view);

            // Keep the modifier keys looking latched after a re-layout
            if (spec.kind == NineDKeySpec.Kind.LATCH_MOD && (latchedMods & spec.modBit) != 0) {
                view.setLatched(true, spec.modBit == KeyboardPacket.MODIFIER_CTRL && ctrlLocked);
            }
        }

        // "Hiện phím" pill, shown next to the Client key while the PC's switch screen is open
        if (showKeysPill != null) {
            parent.removeView(showKeysPill);
        }
        showKeysPill = createShowKeysPill();
        parent.addView(showKeysPill, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        // The edit bar goes last so it is drawn above the keys
        if (editBar != null) {
            parent.removeView(editBar);
        }
        editBar = createEditBar();
        parent.addView(editBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // A notch that moves (landscape turned the other way round) changes no size, so
            // no layout change reports it: the insets do. Never consumed here.
            editBar.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    handler.removeCallbacks(safeAreaCheckRunnable);
                    handler.post(safeAreaCheckRunnable);
                    return insets;
                }
            });
        }

        applyVisibility();
    }

    /** Rebuilds when the cutout insets differ from the ones the default places were fitted to */
    private final Runnable safeAreaCheckRunnable = new Runnable() {
        @Override
        public void run() {
            int w = parent.getWidth(), h = parent.getHeight();
            if (!destroyed && w > 0 && h > 0 && builtW > 0 && !readSafeInsets(w, h).equals(builtSafe)) {
                refreshLayout();
            }
        }
    };

    /**
     * Display cutout insets over the overlay (px, never negative), so default keys are never
     * put under a notch or camera hole. Zero when the window is kept clear of the cutout.
     */
    private Rect readSafeInsets(int w, int h) {
        Rect r = new Rect();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return r;
        }
        WindowInsets insets = parent.getRootWindowInsets();
        DisplayCutout cutout = insets != null ? insets.getDisplayCutout() : null;
        if (cutout == null) {
            return r;
        }
        // The insets are relative to the window; the overlay may not start at its corner
        int[] loc = new int[2];
        parent.getLocationInWindow(loc);
        View root = parent.getRootView();
        int rootW = root != null ? root.getWidth() : 0, rootH = root != null ? root.getHeight() : 0;
        r.left = Math.max(0, cutout.getSafeInsetLeft() - loc[0]);
        r.top = Math.max(0, cutout.getSafeInsetTop() - loc[1]);
        r.right = rootW > 0 ? Math.max(0, cutout.getSafeInsetRight() - (rootW - loc[0] - w)) : 0;
        r.bottom = rootH > 0 ? Math.max(0, cutout.getSafeInsetBottom() - (rootH - loc[1] - h)) : 0;
        // Never more than a quarter of a side (a bad report must not squeeze the keys away)
        r.left = Math.min(r.left, w / 4);
        r.right = Math.min(r.right, w / 4);
        r.top = Math.min(r.top, h / 4);
        r.bottom = Math.min(r.bottom, h / 4);
        return r;
    }

    // ------------------------------------------------------------------ persistence

    /**
     * Saved places made for an older default layout: the keys whose default moved (and the
     * top line, which got the Client key) go back to the new defaults once. Others are kept.
     */
    private void migrateLayout() {
        int version = prefs.getInt(PREF_LAYOUT_VERSION, 1);
        if (version >= NineDKeyDefaults.LAYOUT_VERSION) {
            return;
        }
        SharedPreferences.Editor editor = prefs.edit();
        if (version < 2) {
            for (int id : NineDKeyDefaults.RESET_IN_LAYOUT_2) {
                editor.remove("k" + id);
            }
        }
        if (version < 3) {
            for (int id : NineDKeyDefaults.RESET_IN_LAYOUT_3) {
                editor.remove("k" + id);
            }
        }
        editor.putInt(PREF_LAYOUT_VERSION, NineDKeyDefaults.LAYOUT_VERSION).apply();
        LimeLog.info("9D keys: layout " + version + " -> " + NineDKeyDefaults.LAYOUT_VERSION);
    }

    /** @return {x, y, size} fractions, or null if nothing valid is saved */
    private float[] loadPosition(int id) {
        String key = "k" + id;
        String json = prefs.getString(key, null);
        if (json == null) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(json);
            float x = (float) o.getDouble("x");
            float y = (float) o.getDouble("y");
            float s = (float) o.getDouble("s");
            if (!isFraction(x) || !isFraction(y) || !isFraction(s) || s <= 0) {
                throw new JSONException("out of range");
            }
            return new float[]{x, y, s};
        } catch (JSONException e) {
            // Broken value: drop it and use the default (same as the OSC loader)
            LimeLog.warning("9D keys: removing bad layout entry " + key + ": " + e.getMessage());
            prefs.edit().remove(key).apply();
            return null;
        }
    }

    private static boolean isFraction(float f) {
        return !Float.isNaN(f) && !Float.isInfinite(f) && f >= 0f && f <= 1f;
    }

    /** Saves every key position as fractions of the current overlay size. */
    private void savePositions() {
        // The key margins are relative to the size the keys were built for, which may
        // differ from the parent's size during a resize
        int w = builtW, h = builtH;
        if (w <= 0 || h <= 0 || views.isEmpty()) {
            return;
        }
        SharedPreferences.Editor editor = prefs.edit();
        for (NineDKeyView v : views) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
            try {
                JSONObject o = new JSONObject();
                o.put("x", round4(lp.leftMargin / (double) w));
                o.put("y", round4(lp.topMargin / (double) h));
                o.put("s", round4(lp.width / (double) h));
                editor.putString("k" + v.spec.id, o.toString());
            } catch (JSONException e) {
                LimeLog.warning("9D keys: cannot save " + v.spec.id + ": " + e.getMessage());
            }
        }
        editor.apply();
    }

    private static double round4(double d) {
        return Math.round(d * 10000.0) / 10000.0;
    }

    /** "Default" button: forget the saved layout and rebuild from the defaults. */
    private void resetLayout() {
        prefs.edit().clear().putBoolean(PREF_MENU_OPEN, menuOpen)
                .putInt(PREF_LAYOUT_VERSION, NineDKeyDefaults.LAYOUT_VERSION).apply();
        rebuild();
        Toast.makeText(context, R.string.toast_reset_9d_keys_success, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ edit mode UI

    private LinearLayout createEditBar() {
        float dp = context.getResources().getDisplayMetrics().density;
        int gold = context.getResources().getColor(R.color.nd_gold);
        int redDark = context.getResources().getColor(R.color.nd_red_dark);
        int text = context.getResources().getColor(R.color.nd_text);

        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Math.round(10 * dp);
        bar.setPadding(pad, pad, pad, pad);
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(0xC0160C0A);
        barBg.setCornerRadius(12 * dp);
        barBg.setStroke(Math.max(1, Math.round(dp)), gold);
        bar.setBackground(barBg);

        TextView hint = new TextView(context);
        hint.setText(R.string.nd_edit_hint);
        hint.setTextColor(text);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        hint.setGravity(Gravity.CENTER);
        bar.addView(hint);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = Math.round(8 * dp);
        bar.addView(row, rowLp);

        TextView done = makeEditButton(R.string.nd_edit_done, gold, redDark, dp);
        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setEditing(false);
            }
        });
        TextView reset = makeEditButton(R.string.nd_edit_reset, redDark, gold, dp);
        reset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                resetLayout();
            }
        });

        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLp.leftMargin = btnLp.rightMargin = Math.round(8 * dp);
        row.addView(done, btnLp);
        row.addView(reset, new LinearLayout.LayoutParams(btnLp));

        // Swallow touches on the bar background so they do not reach the stream
        bar.setClickable(true);
        return bar;
    }

    private TextView makeEditButton(int textRes, int bgColor, int textColor, float dp) {
        TextView b = new TextView(context);
        b.setText(textRes);
        b.setTextColor(textColor);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setMinWidth(Math.round(88 * dp));
        int ph = Math.round(16 * dp), pv = Math.round(8 * dp);
        b.setPadding(ph, pv, ph, pv);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(8 * dp);
        bg.setStroke(Math.max(1, Math.round(dp)), context.getResources().getColor(R.color.nd_gold));
        b.setBackground(bg);
        b.setClickable(true);
        b.setFocusable(false);
        return b;
    }

    private void waitForLayout() {
        if (pendingLayoutListener != null) {
            return;
        }
        pendingLayoutListener = new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                if (parent.getWidth() > 0 && parent.getHeight() > 0) {
                    removeLayoutListener();
                    refreshLayout();
                }
            }
        };
        parent.getViewTreeObserver().addOnGlobalLayoutListener(pendingLayoutListener);
    }

    private void removeLayoutListener() {
        if (pendingLayoutListener != null) {
            parent.getViewTreeObserver().removeOnGlobalLayoutListener(pendingLayoutListener);
            pendingLayoutListener = null;
        }
    }

    private void removeViews() {
        for (NineDKeyView v : views) {
            parent.removeView(v);
        }
        views.clear();
        builtW = builtH = 0;
        if (editBar != null) {
            parent.removeView(editBar);
            editBar = null;
        }
        if (showKeysPill != null) {
            parent.removeView(showKeysPill);
            showKeysPill = null;
        }
        editTarget = null;
    }

    private void applyVisibility() {
        boolean chooser = chooserMode && !editing;
        for (NineDKeyView v : views) {
            boolean visible;
            if (chooser) {
                // PC switch screen open: taps must reach it, only the Client key stays
                // (tapping it again closes that screen)
                visible = shown && v.spec.kind == NineDKeySpec.Kind.CLIENT_SWITCH;
            }
            else {
                // Menu keys are forced visible while editing so they can be placed
                visible = shown && (v.spec.group == NineDKeySpec.GROUP_ALWAYS || menuOpen || editing);
            }
            v.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (editBar != null) {
            editBar.setVisibility(shown && editing ? View.VISIBLE : View.GONE);
        }
        if (showKeysPill != null) {
            boolean offer = hideKeysOffer && !chooserMode && !editing;
            boolean pill = shown && (chooser || offer);
            if (pill) {
                showKeysPill.setText(chooser ? R.string.nd_show_keys : R.string.nd_hide_keys);
                placeShowKeysPill();
            }
            showKeysPill.setVisibility(pill ? View.VISIBLE : View.GONE);
        }
    }

    // ------------------------------------------------------------------ PC switch screen

    private TextView createShowKeysPill() {
        float dp = context.getResources().getDisplayMetrics().density;
        TextView pill = new TextView(context);
        pill.setText(R.string.nd_show_keys);
        pill.setTextColor(context.getResources().getColor(R.color.nd_text));
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setGravity(Gravity.CENTER);
        pill.setSingleLine(true);
        int ph = Math.round(14 * dp), pv = Math.round(6 * dp);
        pill.setPadding(ph, pv, ph, pv);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(context.getResources().getColor(R.color.nd_red_dark));
        bg.setCornerRadius(100 * dp);
        bg.setStroke(Math.max(1, Math.round(dp)), context.getResources().getColor(R.color.nd_gold));
        pill.setBackground(bg);
        pill.setClickable(true);
        pill.setFocusable(false);
        pill.setSoundEffectsEnabled(false);
        pill.setVisibility(View.GONE);
        pill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (chooserMode) {
                    // "Hiện phím": the user wants the keys; the PC screen may still be open
                    exitChooserMode(true);
                }
                else if (hideKeysOffer) {
                    // "Ẩn phím": the switch screen is up after all (nothing is sent to the PC)
                    enterChooserMode();
                }
            }
        });
        return pill;
    }

    /** Next to the Client key (right of it, or left when there is no room), same middle line. */
    private void placeShowKeysPill() {
        NineDKeyView client = null;
        for (NineDKeyView v : views) {
            if (v.spec.kind == NineDKeySpec.Kind.CLIENT_SWITCH) {
                client = v;
            }
        }
        int w = builtW, h = builtH;
        if (w <= 0 || h <= 0) {
            return;
        }
        float dp = context.getResources().getDisplayMetrics().density;
        int gap = Math.round(8 * dp);
        showKeysPill.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST));
        int pw = showKeysPill.getMeasuredWidth(), ph = showKeysPill.getMeasuredHeight();

        int left, top;
        if (client != null && !chooserMode) {
            // "Ẩn phím" (keys shown): below and right of Client, clear of the top line and of
            // the left column
            FrameLayout.LayoutParams c = (FrameLayout.LayoutParams) client.getLayoutParams();
            top = c.topMargin + c.height + gap;
            left = c.leftMargin + c.width + gap;
            if (left + pw > w) {
                left = c.leftMargin - gap - pw;
            }
        }
        else if (client != null) {
            FrameLayout.LayoutParams c = (FrameLayout.LayoutParams) client.getLayoutParams();
            top = c.topMargin + (c.height - ph) / 2;
            left = c.leftMargin + c.width + gap;
            if (left + pw > w) {
                left = c.leftMargin - gap - pw;
            }
        }
        else {
            left = builtSafe.left + gap;
            top = builtSafe.top + gap;
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) showKeysPill.getLayoutParams();
        int l = clamp(left, 0, w - pw), t = clamp(top, 0, h - ph);
        if (lp.leftMargin != l || lp.topMargin != t || lp.gravity != (Gravity.TOP | Gravity.START)) {
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = l;
            lp.topMargin = t;
            showKeysPill.setLayoutParams(lp);
        }
    }

    /**
     * The PC's switch screen was just opened (F24 sent): every key goes away (all released,
     * so taps on the stream are plain clicks on the switch screen) except Client and a
     * "Hiện phím" pill. The keys come back after the next tap on a card or "Quay lại" of that
     * screen (the launcher closes it on such a tap), on Client again, on the pill, or after
     * the launcher's own 60 s timeout.
     */
    public void enterChooserMode() {
        if (destroyed) {
            return;
        }
        if (editing) {
            setEditing(false);
        }
        releaseAll();
        chooserMode = true;
        chooserMaybeOpenUntil = 0;
        hideKeysOffer = false;
        handler.removeCallbacks(hideKeysOfferEndRunnable);
        chooserTapCandidate = false;
        handler.removeCallbacks(chooserTapShowRunnable);
        handler.removeCallbacks(chooserExitRunnable);
        handler.postDelayed(chooserExitRunnable, CHOOSER_TIMEOUT_MS);
        applyVisibility();
    }

    /**
     * Shows the keys again.
     *
     * @param maybeStillOpen the PC's switch screen may still be open (a tap on the
     *                       "Mở thêm client" side, or the user's "Hiện phím"): the next
     *                       Client press then keeps the keys and offers "Ẩn phím"
     */
    private void exitChooserMode(boolean maybeStillOpen) {
        handler.removeCallbacks(chooserExitRunnable);
        handler.removeCallbacks(chooserTapShowRunnable);
        chooserTapCandidate = false;
        if (!chooserMode) {
            return;
        }
        chooserMode = false;
        chooserMaybeOpenUntil = maybeStillOpen ? SystemClock.uptimeMillis() + CHOOSER_TIMEOUT_MS : 0;
        if (!destroyed) {
            applyVisibility();
        }
    }

    /** Stream started or ended: the PC's switch screen is gone, keys shown, nothing pending. */
    public void resetChooserState() {
        exitChooserMode(false);
        chooserMaybeOpenUntil = 0;
        endHideKeysOffer();
    }

    public boolean isChooserMode() {
        return chooserMode;
    }

    /**
     * The Client key (or the menu entry) is about to send F24, which opens the PC's switch
     * screen or closes it. Called before the key is sent.
     */
    public void clientSwitchPressed() {
        if (destroyed) {
            return;
        }
        if (chooserMode) {
            // This press closes the switch screen
            exitChooserMode(false);
            return;
        }
        if (hideKeysOffer || SystemClock.uptimeMillis() < chooserMaybeOpenUntil) {
            // Not sure whether the screen is open: this press may close it, so the keys stay
            // (hiding them over the game would turn the next taps into game clicks); "Ẩn phím"
            // hides them if the screen did come up
            chooserMaybeOpenUntil = 0;
            releaseAll();
            hideKeysOffer = true;
            handler.removeCallbacks(hideKeysOfferEndRunnable);
            handler.postDelayed(hideKeysOfferEndRunnable, CHOOSER_TIMEOUT_MS);
            applyVisibility();
            return;
        }
        enterChooserMode();
    }

    private void endHideKeysOffer() {
        handler.removeCallbacks(hideKeysOfferEndRunnable);
        if (!hideKeysOffer) {
            return;
        }
        hideKeysOffer = false;
        if (!destroyed) {
            applyVisibility();
        }
    }

    /**
     * What a tap at this screen point does on the PC's switch screen, from the launcher's
     * layout (MobileChooseLayoutGet, fractions of its window = the video): cards from 20 % to
     * 66 % high within 12..88 % wide (two cards meet at the middle, the right one is the
     * "Mở thêm client" card when there is one), "Quay lại" centred at 73..82 %.
     */
    private int chooserHit(float rawX, float rawY) {
        float[] f = new float[2];
        if (!sink.videoFraction(rawX, rawY, f)) {
            return CHOOSER_HIT_NONE;
        }
        float fx = f[0], fy = f[1];
        if (fy >= 0.725f && fy <= 0.825f && Math.abs(fx - 0.5f) <= 0.10f) {
            return CHOOSER_HIT_CLOSES;
        }
        if (fy >= 0.195f && fy <= 0.665f && fx >= 0.115f && fx <= 0.885f) {
            return fx < 0.49f ? CHOOSER_HIT_CLOSES : CHOOSER_HIT_MAYBE;
        }
        return CHOOSER_HIT_NONE;
    }

    /** Follows a stream gesture while the switch screen is open: a completed tap on a card or
     *  "Quay lại" shows the keys; any tap restarts the 60 s like the launcher. */
    private void chooserStreamTouch(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                chooserTapCandidate = true;
                chooserTapDownTime = event.getEventTime();
                chooserTapX = event.getRawX();
                chooserTapY = event.getRawY();
                // The launcher counts its 60 s again from each tap
                handler.removeCallbacks(chooserExitRunnable);
                handler.postDelayed(chooserExitRunnable, CHOOSER_TIMEOUT_MS);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                chooserTapCandidate = false;
                break;
            case MotionEvent.ACTION_MOVE: {
                float dx = event.getRawX() - chooserTapX, dy = event.getRawY() - chooserTapY;
                float max = touchSlop * 4f;
                if (dx * dx + dy * dy > max * max) {
                    chooserTapCandidate = false;
                }
                break;
            }
            case MotionEvent.ACTION_UP:
                if (chooserTapCandidate && event.getEventTime() - chooserTapDownTime <= CHOOSER_TAP_MAX_MS) {
                    // The launcher acts when the button goes up on the item it went down on
                    int hit = chooserHit(chooserTapX, chooserTapY);
                    if (hit != CHOOSER_HIT_NONE && hit == chooserHit(event.getRawX(), event.getRawY())) {
                        // A card / "Quay lại": the screen closes on it (maybe not, for the
                        // "Mở thêm client" side); a tap elsewhere leaves it open
                        chooserTapMaybe = hit == CHOOSER_HIT_MAYBE;
                        handler.removeCallbacks(chooserTapShowRunnable);
                        handler.postDelayed(chooserTapShowRunnable, CHOOSER_TAP_SHOW_DELAY_MS);
                    }
                }
                chooserTapCandidate = false;
                break;
            default:
                break;
        }
    }

    void requestClientSwitch() {
        // Nothing may stay pressed on the PC while its switch screen is up
        releaseAll();
        sink.switchClient();
    }

    public void show() {
        shown = true;
        applyVisibility();
    }

    /** Hides the keys and releases everything that is held. */
    public void hide() {
        releaseAll();
        if (editing) {
            // Leaving the stream (stop / PiP) ends edit mode; keep the changes
            savePositions();
            editing = false;
            invalidateAll();
        }
        shown = false;
        applyVisibility();
    }

    private void invalidateAll() {
        for (NineDKeyView v : views) {
            v.invalidate();
        }
    }

    public void setOpacity(int opacity) {
        this.opacity = opacity;
        for (NineDKeyView v : views) {
            v.setOpacity(opacity);
        }
    }

    public boolean isEditing() {
        return editing;
    }

    public void destroy() {
        releaseAll();
        removeLayoutListener();
        parent.removeOnLayoutChangeListener(parentLayoutListener);
        handler.removeCallbacks(relayoutRunnable);
        removeViews();
        destroyed = true;
        // The stream is going away: no camera pad step or cursor return any more
        handler.removeCallbacks(camStepRunnable);
        handler.removeCallbacks(camRestoreRunnable);
        stopCamFrames();
        camCursorParked = false;
        handler.removeCallbacks(chooserExitRunnable);
        handler.removeCallbacks(chooserTapShowRunnable);
        handler.removeCallbacks(hideKeysOfferEndRunnable);
        handler.removeCallbacks(safeAreaCheckRunnable);
        chooserMode = false;
        hideKeysOffer = false;
    }

    // ------------------------------------------------------------------ menu / edit

    void toggleMenu() {
        menuOpen = !menuOpen;
        if (!menuOpen) {
            // Release menu keys that are still held by another finger
            for (NineDKeyView v : views) {
                if (v.spec.group == NineDKeySpec.GROUP_MENU && v.isPressedKey()) {
                    v.resetState();
                    sendKeyUpNow(v.spec.vk);
                }
            }
        }
        prefs.edit().putBoolean(PREF_MENU_OPEN, menuOpen).apply();
        applyVisibility();
    }

    void toggleKeyboard() {
        sink.toggleKeyboard();
    }

    void toggleFill() {
        sink.toggleFill();
    }

    void requestQuit() {
        // Nothing may stay pressed on the PC behind the dialog
        releaseAll();
        sink.requestQuit();
    }

    void setEditing(boolean edit) {
        if (edit == editing) {
            return;
        }
        if (edit) {
            // Nothing may stay pressed on the PC while keys are being moved
            releaseAll();
            editing = true;
            // (The switch screen mode hides ✎, so this only comes from the edit key)
            chooserMode = false;
            handler.removeCallbacks(chooserExitRunnable);
            handler.removeCallbacks(chooserTapShowRunnable);
            hideKeysOffer = false;
            handler.removeCallbacks(hideKeysOfferEndRunnable);
        }
        else {
            savePositions();
            editing = false;
            editTarget = null;
            Toast.makeText(context, R.string.nd_edit_saved, Toast.LENGTH_SHORT).show();
        }
        applyVisibility();
        invalidateAll();
    }

    /**
     * Edit mode: drag a key to move it, drag its bottom-right corner to resize it.
     * Tapping the edit key (without dragging) leaves edit mode.
     */
    void onEditTouch(NineDKeyView view, MotionEvent e) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
        int w = builtW, h = builtH;

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                editTarget = view;
                editStartRawX = e.getRawX();
                editStartRawY = e.getRawY();
                editStartLeft = lp.leftMargin;
                editStartTop = lp.topMargin;
                editStartSize = lp.width;
                editMoved = false;
                editResizing = e.getX() >= view.getWidth() * 0.7f && e.getY() >= view.getHeight() * 0.7f;
                break;

            case MotionEvent.ACTION_MOVE: {
                if (editTarget != view || w <= 0 || h <= 0) {
                    break;
                }
                float dx = e.getRawX() - editStartRawX;
                float dy = e.getRawY() - editStartRawY;
                if (!editMoved && Math.abs(dx) < touchSlop && Math.abs(dy) < touchSlop) {
                    break;
                }
                editMoved = true;

                if (editResizing) {
                    // Keep it round: one size from the larger drag direction
                    int minSize = Math.round(h * MIN_EDIT_SIZE);
                    int maxSize = Math.round(h * MAX_EDIT_SIZE);
                    int size = editStartSize + Math.round(Math.max(dx, dy));
                    size = clamp(size, minSize, maxSize);
                    size = Math.min(size, Math.min(w - lp.leftMargin, h - lp.topMargin));
                    lp.width = lp.height = Math.max(1, size);
                }
                else {
                    lp.leftMargin = clamp(editStartLeft + Math.round(dx), 0, w - lp.width);
                    lp.topMargin = clamp(editStartTop + Math.round(dy), 0, h - lp.height);
                }
                view.setLayoutParams(lp);
                break;
            }

            case MotionEvent.ACTION_UP:
                if (editTarget == view && !editMoved && view.spec.kind == NineDKeySpec.Kind.EDIT_TOGGLE) {
                    editTarget = null;
                    setEditing(false);
                    return;
                }
                editTarget = null;
                break;

            case MotionEvent.ACTION_CANCEL:
                editTarget = null;
                break;

            default:
                break;
        }
    }

    // ------------------------------------------------------------------ keys

    void keyDown(NineDKeySpec spec) {
        final int vk = spec.vk;
        if (vk == 0) {
            return;
        }
        Runnable pendingUp = pendingKeyUps.remove(vk);
        if (pendingUp != null) {
            // Quick second tap while the first tap's stretched KEY_UP is still waiting:
            // finish that tap now, then press again (otherwise this press would be lost)
            handler.removeCallbacks(pendingUp);
            finishKeyUp(vk);
        }
        if (heldVks.contains(vk)) {
            return;
        }

        // Lift latched modifiers that must not combine with this key, then press it
        byte suspend = (byte) (modsToSuspend(vk) & latchedMods);
        if (suspend != 0) {
            suspendedFor.put(vk, suspend);
            updateSuspendedMods();
        }
        heldVks.add(vk);
        sink.key(vk, true, hostMods());

        if ((latchedMods & KeyboardPacket.MODIFIER_CTRL) != 0 && !ctrlLocked) {
            ctrlOneShotUsed = true;
        }
    }

    void keyUp(NineDKeySpec spec, long downTime) {
        final int vk = spec.vk;
        long held = SystemClock.uptimeMillis() - downTime;
        if (held >= MIN_HOLD_MS) {
            finishKeyUp(vk);
        }
        else {
            // Too short for the game to notice: keep it down a little longer
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    if (pendingKeyUps.get(vk) == this) {
                        pendingKeyUps.remove(vk);
                    }
                    finishKeyUp(vk);
                }
            };
            Runnable old = pendingKeyUps.put(vk, r);
            if (old != null) {
                handler.removeCallbacks(old);
            }
            handler.postDelayed(r, MIN_HOLD_MS - held);
        }
    }

    /** Latched modifiers the PC must not see together with this overlay key. */
    private static byte modsToSuspend(int vk) {
        if (isModifierVk(vk)) {
            return 0;
        }
        // Alt is only for Alt + stream click (khinh cong)
        byte mods = KeyboardPacket.MODIFIER_ALT;
        if (vk == NineDKeyDefaults.VK_ESCAPE) {
            // Ctrl+Esc opens the Start menu on the PC
            mods |= KeyboardPacket.MODIFIER_CTRL;
        }
        return mods;
    }

    private static boolean isModifierVk(int vk) {
        return vk == NineDKeyDefaults.VK_LCONTROL || vk == NineDKeyDefaults.VK_LMENU || vk == VK_LSHIFT;
    }

    /** Modifiers that are really down on the PC right now. */
    private byte hostMods() {
        return (byte) (latchedMods & ~suspendedMods);
    }

    /**
     * Brings the PC's modifier keys in line with {@link #suspendedFor}: lifts the latched
     * modifiers that a held key needs lifted, and presses again the ones no longer needed.
     */
    private void updateSuspendedMods() {
        byte wanted = 0;
        for (byte b : suspendedFor.values()) {
            wanted |= b;
        }
        wanted &= latchedMods;

        byte[] bits = {KeyboardPacket.MODIFIER_CTRL, KeyboardPacket.MODIFIER_ALT, KeyboardPacket.MODIFIER_SHIFT};
        for (byte bit : bits) {
            boolean isSuspended = (suspendedMods & bit) != 0;
            boolean shouldSuspend = (wanted & bit) != 0;
            if (shouldSuspend && !isSuspended) {
                suspendedMods |= bit;
                sink.key(vkForModifier(bit), false, hostMods());
            }
            else if (!shouldSuspend && isSuspended) {
                suspendedMods &= ~bit;
                if ((latchedMods & bit) != 0) {
                    // Still latched: press it again on the PC
                    sink.key(vkForModifier(bit), true, hostMods());
                }
            }
        }
    }

    private void finishKeyUp(int vk) {
        sendKeyUpNow(vk);

        // One-shot Ctrl: released after the key it was combined with
        if (ctrlOneShotUsed && !ctrlLocked && (latchedMods & KeyboardPacket.MODIFIER_CTRL) != 0
                && !anyNonModifierHeld()) {
            ctrlOneShotUsed = false;
            releaseModifier(KeyboardPacket.MODIFIER_CTRL);
        }
    }

    private void sendKeyUpNow(int vk) {
        if (heldVks.remove(vk)) {
            // Key up carries the modifiers that are still held (same as a real keyboard)
            sink.key(vk, false, hostMods());
        }
        if (suspendedFor.remove(vk) != null) {
            // Press latched modifiers again once no held key needs them lifted
            updateSuspendedMods();
        }
    }

    private boolean anyNonModifierHeld() {
        for (int vk : heldVks) {
            // Modifiers do not keep a one-shot Ctrl alive
            if (!isModifierVk(vk)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ modifiers

    void modifierDown(NineDKeyView view) {
        NineDKeySpec spec = view.spec;
        if ((latchedMods & spec.modBit) != 0) {
            // Tapping a latched modifier releases it (and any lock)
            releaseModifier(spec.modBit);
            view.setLatched(false, false);
            return;
        }

        latchedMods |= spec.modBit;
        heldVks.add(spec.vk);

        // A key that must not combine with this modifier is still held (e.g. Tab while Alt
        // is tapped): keep the modifier up on the PC until that key is released
        boolean suspend = false;
        for (int vk : heldVks) {
            if ((modsToSuspend(vk) & spec.modBit) != 0) {
                Byte old = suspendedFor.get(vk);
                suspendedFor.put(vk, (byte) ((old != null ? old : 0) | spec.modBit));
                suspend = true;
            }
        }
        if (suspend) {
            suspendedMods |= spec.modBit;
        }
        else {
            sink.key(spec.vk, true, hostMods());
        }
        if (spec.modBit == KeyboardPacket.MODIFIER_CTRL) {
            ctrlLocked = false;
            ctrlOneShotUsed = false;
        }
        view.setLatched(true, false);
    }

    void modifierUp(NineDKeyView view, long heldMs) {
        NineDKeySpec spec = view.spec;
        if (spec.modBit == KeyboardPacket.MODIFIER_CTRL
                && (latchedMods & KeyboardPacket.MODIFIER_CTRL) != 0
                && heldMs >= CTRL_LOCK_MS) {
            // Long press: Ctrl stays down until tapped again
            ctrlLocked = true;
            view.setLatched(true, true);
        }
    }

    private void releaseModifier(byte modBit) {
        if ((latchedMods & modBit) == 0) {
            return;
        }
        latchedMods &= ~modBit;
        int vk = vkForModifier(modBit);
        boolean wasSuspended = (suspendedMods & modBit) != 0;
        suspendedMods &= ~modBit;
        if (heldVks.remove(vk) && !wasSuspended) {
            // (A suspended modifier is already up on the PC)
            sink.key(vk, false, hostMods());
        }
        if (modBit == KeyboardPacket.MODIFIER_CTRL) {
            ctrlLocked = false;
            ctrlOneShotUsed = false;
        }
        for (NineDKeyView v : views) {
            if (v.spec.kind == NineDKeySpec.Kind.LATCH_MOD && v.spec.modBit == modBit) {
                v.setLatched(false, false);
            }
        }
    }

    private static int vkForModifier(byte modBit) {
        switch (modBit) {
            case KeyboardPacket.MODIFIER_CTRL:
                return NineDKeyDefaults.VK_LCONTROL;
            case KeyboardPacket.MODIFIER_ALT:
                return NineDKeyDefaults.VK_LMENU;
            case KeyboardPacket.MODIFIER_SHIFT:
                return VK_LSHIFT;
            default:
                return 0;
        }
    }

    // ------------------------------------------------------------------ camera pad
    //
    // The game turns the camera while the right mouse button is held, by the relative
    // mouse movement (0.25 degree per count, XProc_MainGame::OnMousePoll), so the pad
    // is a right button drag. The game does not hide or lock the cursor, so the PC cursor
    // drifts along; a right button release over the bag, quick slots, buffs or party
    // bar does something there (use / sell an item, cancel a buff...). So:
    //  - a tap without movement sends nothing;
    //  - past a small threshold the cursor is parked on a safe point of the 3D world
    //    (above the character, below the top-center windows), then the right button is
    //    pressed there and the finger movement is sent as relative mouse moves;
    //  - an absolute cursor move is never sent while the button is down; when the cursor
    //    may have drifted too far, the button is released, the cursor is parked again and
    //    the button pressed again (on the other of two points, so Windows never sees a
    //    double click, which opens the party menu on a player);
    //  - the movement is sent once per display frame, smoothed, and a re-park backlog is
    //    caught up gradually (no jump after the button is pressed again);
    //  - on release the button goes up first, then the cursor goes back;
    //  - while a finger is on the stream (tap to walk / attack with the other hand) the
    //    stream input owns the cursor: the button goes up at once, nothing is pressed
    //    until all stream fingers are up (plus a short wait for the stream's own clicks),
    //    then the camera finger must move a little again to start a new drag.

    private static final int CAM_IDLE = 0;
    /** Finger down, not moved enough yet: nothing sent */
    private static final int CAM_TRACKING = 1;
    /** Cursor parked, the right button is pressed after CAM_PRESS_DELAY_MS */
    private static final int CAM_ARMING = 2;
    /** Right button down: finger moves are sent */
    private static final int CAM_DRAGGING = 3;
    /** Right button released to re-park the cursor after CAM_RELEASE_DELAY_MS */
    private static final int CAM_RECENTER_UP = 4;
    /** Cursor re-parked, the right button is pressed again after CAM_PRESS_DELAY_MS */
    private static final int CAM_RECENTER_PARKED = 5;
    /** Re-parked while the finger rested (see CAM_LULL_*): the button is pressed again as
     *  soon as the finger moves on (at once when the cursor has been parked long enough) */
    private static final int CAM_LULL_PARKED = 7;
    /** A finger is (or was just) on the stream: the camera finger is followed but nothing
     *  is sent; it goes back to CAM_TRACKING once the stream is free */
    private static final int CAM_PAUSED = 6;

    /** Finger movement (dp) before the drag starts */
    private static final float CAM_START_DP = 8f;
    /** Mouse counts per dp of finger movement at "Normal" (0.5 degree per dp) */
    private static final float CAM_COUNTS_PER_DP = 2f;
    /** Multiplier by the "Camera speed" setting: Slow / Normal / Fast (same as iOS) */
    private static final float[] CAM_SPEED_MULT = {0.6f, 1.0f, 1.6f};
    /** Wait after parking the cursor before pressing: a few game frames, and past the
     *  game's 50 ms "mouse on game" cache (ND_MouseOnGame) */
    private static final long CAM_PRESS_DELAY_MS = 50;
    /** Wait after releasing the button before the cursor moves (re-park or return), so
     *  the game handles the release where the button was held */
    private static final long CAM_RELEASE_DELAY_MS = 40;
    /** Same wait for a re-park in the middle of a drag (1.2.1b: was 40). About one game
     *  frame; both the drifted point and the park points are on the 3D world, so the release
     *  is harmless on either even when network jitter brings the two closer together. */
    private static final long CAM_REPARK_RELEASE_MS = 20;
    /** Counts sent in one direction (right, left, down or up, each counted on its own; motion
     *  back gives no room back) since the last press before the cursor is re-parked; same
     *  values as iOS. Windows pointer acceleration may move the cursor further than the
     *  counts but never further than (gain x counts in that direction), so the worst case
     *  drift is the same as with the old path length, with fewer re-parks on a wobbly drag. */
    private static final int CAM_DRIFT_X = 200;
    private static final int CAM_DRIFT_Y = 80;

    // Smooth sending (1.2.1). The finger movement is collected as it comes and sent once per
    // display frame (Choreographer), through a light low-pass, whole counts only with the
    // fraction kept. A backlog (movement made while the button was up for a re-park) is sent
    // at most CAM_CATCHUP times as fast as the finger moves, so it never comes as one jump.
    /** Low-pass time constant of the sending (s): about one frame of added delay */
    private static final float CAM_SMOOTH_TAU_S = 0.018f;
    /** Time constant of the finger speed estimate (s) */
    private static final float CAM_SPEED_TAU_S = 0.06f;
    /** While catching up, at most this many times the finger speed (1.2.1b: was 2, a visible
     *  surge after each re-park) */
    private static final float CAM_CATCHUP = 1.5f;
    /** Of the movement made while the button was up for a re-park, only about this much
     *  finger time is kept (s); the rest is dropped, so the camera never races to catch up
     *  (it turns a little less than the finger: about 40 ms of movement per re-park) */
    private static final float CAM_BACKLOG_KEEP_S = 0.035f;
    /** Re-park early while the finger rests on the pad (nothing turns then, so the stop
     *  is not seen), when the finger speed is below this (counts/s)... */
    private static final float CAM_LULL_SPEED = 15f;
    /** ...and this share of the drift limit is used in some direction */
    private static final float CAM_LULL_USED = 0.35f;
    /** Movement (counts) after a rest re-park before the button is pressed again: the press
     *  is always followed by a move (a press + release on the spot would be a right click) */
    private static final float CAM_RESUME_COUNTS = 3f;
    /** A backlog with the finger still drains with this time constant at least (s) */
    private static final float CAM_DRAIN_TAU_S = 0.08f;
    /** Counts per frame that may always be sent (tiny movements are never held back) */
    private static final float CAM_MIN_STEP = 1.5f;
    /** Two safe points (fractions of the video), used in turn; 1% apart (> 8 px). A little
     *  lower than a third: the target / zone windows are at the top */
    private static final float[] CAM_PARK_X = {0.50f, 0.51f};
    private static final float CAM_PARK_Y = 0.36f;
    /** Wait after the last stream finger is up before the pad may press again: longer than
     *  the stream's delayed left button up (100 ms, AbsoluteTouchContext) */
    private static final long CAM_STREAM_FREE_DELAY_MS = 150;

    private NineDKeyView camView;
    private int camPhase = CAM_IDLE;
    private float camStartX, camStartY, camLastX, camLastY;
    /** Counts per pixel for this drag */
    private float camCountsPerPx;
    /** Finger movement not sent yet, in counts */
    private float camAccX, camAccY;
    /** Smoothed movement taken from camAcc but not sent yet (less than one count) */
    private float camOutX, camOutY;
    /** Finger movement since the last frame (for the speed estimate), in counts */
    private float camInX, camInY;
    /** Smoothed finger speed, counts per second */
    private float camSpeed;
    /** Time of the last frame the pad sent on (0 = first frame of a press) */
    private long camLastFrameNanos;
    /** Length of the last frame (s), for the last step at finger up */
    private float camLastDt = 1f / 60f;
    /** The re-park under way was started by a rest of the finger (CAM_LULL_PARKED next) */
    private boolean camLullRepark;
    /** When the cursor was last parked (uptime ms) */
    private long camParkedAt;
    private boolean camFrameScheduled;
    private Choreographer choreographer;
    /** Counts sent in each direction since the right button was last pressed */
    private int camDriftPosX, camDriftNegX, camDriftPosY, camDriftNegY;
    private boolean camRmbDown;
    /** The cursor is on a park point and has not been put back yet */
    private boolean camCursorParked;
    /** Park point the cursor was last put on */
    private int camParkIdx;
    /** Park point of the last right button press: the next press is always on the other
     *  one, even when drags were cancelled between (no Windows double click) */
    private int camLastPressIdx = 1;
    /** Fingers on the stream, by the view that gets them (each view gets its own split
     *  touch stream); set from each event so a lost event heals on the next one */
    private final Map<View, Integer> streamFingers = new HashMap<>();
    /** The pad may not press before this time (uptime ms), see CAM_STREAM_FREE_DELAY_MS */
    private long camStreamFreeAt;

    private final Runnable camStepRunnable = new Runnable() {
        @Override
        public void run() {
            camStep();
        }
    };
    private final Choreographer.FrameCallback camFrameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            camFrameScheduled = false;
            camFrame(frameTimeNanos);
        }
    };
    private final Runnable camRestoreRunnable = new Runnable() {
        @Override
        public void run() {
            // Only when no new drag has parked the cursor again meanwhile
            if (!destroyed && camCursorParked
                    && (camPhase == CAM_IDLE || camPhase == CAM_TRACKING || camPhase == CAM_PAUSED)) {
                camCursorParked = false;
                sink.restoreCursor();
            }
        }
    };

    private boolean cameraInputAllowed() {
        return !destroyed && shown && !editing;
    }

    void cameraDown(NineDKeyView view, float x, float y) {
        if (!cameraInputAllowed()) {
            return;
        }
        if (camView != null && camView != view) {
            // Only one drag at a time
            return;
        }
        if (camPhase != CAM_IDLE) {
            cameraEnd();
        }
        camView = view;
        // A finger on the stream owns the cursor: wait until it is up
        camPhase = streamBusy() ? CAM_PAUSED : CAM_TRACKING;
        camStartX = camLastX = x;
        camStartY = camLastY = y;
        camAccX = camAccY = 0f;
        camOutX = camOutY = 0f;
        camInX = camInY = 0f;
        camSpeed = 0f;

        // Read the setting at each drag (it is changed outside the stream)
        int speed = PreferenceConfiguration.readNineDCameraSpeed(
                PreferenceManager.getDefaultSharedPreferences(context));
        float density = context.getResources().getDisplayMetrics().density;
        camCountsPerPx = CAM_COUNTS_PER_DP * CAM_SPEED_MULT[speed] / (density > 0 ? density : 1f);
    }

    void cameraMove(NineDKeyView view, float x, float y) {
        if (view != camView || camPhase == CAM_IDLE) {
            return;
        }
        if (!cameraInputAllowed()) {
            cameraEnd();
            return;
        }
        // Only collected here; sent once per display frame (camFrame). A touch event may hold
        // several samples (or come at the touch rate when the window has unbuffered input);
        // the newest position covers them all.
        float ddx = (x - camLastX) * camCountsPerPx;
        float ddy = (y - camLastY) * camCountsPerPx;
        camAccX += ddx;
        camAccY += ddy;
        camInX += ddx;
        camInY += ddy;
        camLastX = x;
        camLastY = y;

        switch (camPhase) {
            case CAM_TRACKING: {
                float density = context.getResources().getDisplayMetrics().density;
                float dx = x - camStartX, dy = y - camStartY;
                float startPx = CAM_START_DP * (density > 0 ? density : 1f);
                if (dx * dx + dy * dy >= startPx * startPx) {
                    // Start: park the cursor, press the button a little later. The movement
                    // so far stays in camAcc and is sent (smoothly) from the press on.
                    handler.removeCallbacks(camRestoreRunnable);
                    parkCursor();
                    camPhase = CAM_ARMING;
                    handler.postDelayed(camStepRunnable, CAM_PRESS_DELAY_MS);
                }
                break;
            }
            case CAM_DRAGGING:
                scheduleCamFrame();
                break;
            case CAM_LULL_PARKED:
                if (Math.hypot(camAccX, camAccY) >= CAM_RESUME_COUNTS) {
                    // The finger moves on: press again, at once when the cursor has been on
                    // the park point for the press delay already (the usual case)
                    camPhase = CAM_RECENTER_PARKED;
                    long wait = camParkedAt + CAM_PRESS_DELAY_MS - SystemClock.uptimeMillis();
                    if (wait <= 0) {
                        camStep();
                    }
                    else {
                        handler.postDelayed(camStepRunnable, wait);
                    }
                }
                break;
            case CAM_PAUSED:
                // Nothing is sent for the movement while the stream had a finger; once it
                // is free, start over as a new drag from here (small threshold again)
                camAccX = camAccY = 0f;
                camInX = camInY = 0f;
                if (!streamBusy()) {
                    camPhase = CAM_TRACKING;
                    camStartX = x;
                    camStartY = y;
                }
                break;
            default:
                // Arming / re-parking: keep the movement for after the press
                break;
        }
    }

    void cameraUp(NineDKeyView view) {
        if (view != camView) {
            return;
        }
        cameraEnd();
    }

    private void parkCursor() {
        // Not the point of the last press, so two presses in a row are never on the same
        // point (a drag cancelled before its press does not change the turn)
        camParkIdx = 1 - camLastPressIdx;
        sink.cursorTo(CAM_PARK_X[camParkIdx], CAM_PARK_Y);
        camCursorParked = true;
        camParkedAt = SystemClock.uptimeMillis();
    }

    /** A finger is on the stream, or one was lifted less than CAM_STREAM_FREE_DELAY_MS ago */
    private boolean streamBusy() {
        return !streamFingers.isEmpty() || SystemClock.uptimeMillis() < camStreamFreeAt;
    }

    /**
     * Called by the activity for each finger event on the stream (before it is handled),
     * so the pad never holds the right button while the stream input moves the cursor
     * or clicks: the button goes up at once and the drag waits until the stream is free.
     *
     * @param source the view that got the event (each view has its own touch stream)
     */
    public void onStreamTouch(View source, MotionEvent event) {
        if (chooserMode) {
            chooserStreamTouch(event);
        }

        int fingers;
        boolean newFinger = false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                newFinger = true;
                fingers = event.getPointerCount();
                break;
            case MotionEvent.ACTION_MOVE:
                fingers = event.getPointerCount();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                fingers = event.getPointerCount() - 1;
                break;
            case MotionEvent.ACTION_CANCEL:
                fingers = 0;
                break;
            default:
                return;
        }

        boolean hadFingers = !streamFingers.isEmpty();
        if (fingers > 0) {
            streamFingers.put(source, fingers);
        }
        else {
            streamFingers.remove(source);
        }
        if (hadFingers && streamFingers.isEmpty()) {
            // Let the stream's own (delayed) button ups go first
            camStreamFreeAt = SystemClock.uptimeMillis() + CAM_STREAM_FREE_DELAY_MS;
        }

        if (newFinger) {
            cameraPauseForStream();
        }
    }

    /** The activity did not take a gesture's first event: that view gets nothing more. */
    public void onStreamGestureDropped(View source) {
        if (streamFingers.remove(source) != null && streamFingers.isEmpty()) {
            camStreamFreeAt = SystemClock.uptimeMillis() + CAM_STREAM_FREE_DELAY_MS;
        }
    }

    /** Right button up at once, no timed press; the drag goes on after the stream is free. */
    private void cameraPauseForStream() {
        if (camPhase == CAM_IDLE || camPhase == CAM_PAUSED) {
            // (A cursor still parked from an ended drag goes back by its pending restore)
            return;
        }
        handler.removeCallbacks(camStepRunnable);
        stopCamFrames();
        if (camRmbDown) {
            // Queued before anything the stream sends for this finger
            camRmbDown = false;
            sink.mouseButton(MouseButtonPacket.BUTTON_RIGHT, false);
        }
        camPhase = CAM_PAUSED;
        clearCamMotion();
        if (camCursorParked && !destroyed) {
            // Back to where the stream input put it, after the release like cameraEnd();
            // the stream's own positions for this finger then win (the restore resends the
            // last stream position, so it never undoes them)
            handler.removeCallbacks(camRestoreRunnable);
            handler.postDelayed(camRestoreRunnable, CAM_RELEASE_DELAY_MS);
        }
    }

    /** Timed steps: press after arming, re-park after a release, press after re-parking. */
    private void camStep() {
        if (!cameraInputAllowed()) {
            cameraEnd();
            return;
        }
        switch (camPhase) {
            case CAM_ARMING:
            case CAM_RECENTER_PARKED:
                if (streamBusy()) {
                    // (onStreamTouch already paused the drag; never press under a finger)
                    cameraPauseForStream();
                    break;
                }
                if (camPhase == CAM_RECENTER_PARKED && !camLullRepark) {
                    // Movement made while the button was up: only a couple of frames of it
                    // are kept (sent a little faster than the finger), the rest is dropped
                    // (after a rest re-park it is just the small start of the next swipe)
                    float keep = Math.max(CAM_MIN_STEP, camSpeed * CAM_BACKLOG_KEEP_S);
                    float backlog = (float) Math.hypot(camAccX, camAccY);
                    if (backlog > keep) {
                        camAccX *= keep / backlog;
                        camAccY *= keep / backlog;
                    }
                }
                sink.mouseButton(MouseButtonPacket.BUTTON_RIGHT, true);
                camRmbDown = true;
                camLastPressIdx = camParkIdx;
                camDriftPosX = camDriftNegX = camDriftPosY = camDriftNegY = 0;
                camPhase = CAM_DRAGGING;
                // The movement made while the button was up is sent smoothly from the next
                // frame on (see camFrame); the speed estimate ignores that gap
                camInX = camInY = 0f;
                camLastFrameNanos = 0;
                scheduleCamFrame();
                break;
            case CAM_RECENTER_UP:
                parkCursor();
                if (camLullRepark && Math.hypot(camAccX, camAccY) < CAM_RESUME_COUNTS) {
                    // Still resting: press when the finger moves on (cameraMove)
                    camPhase = CAM_LULL_PARKED;
                    break;
                }
                camPhase = CAM_RECENTER_PARKED;
                handler.postDelayed(camStepRunnable, CAM_PRESS_DELAY_MS);
                break;
            default:
                break;
        }
    }

    private void scheduleCamFrame() {
        if (camFrameScheduled || destroyed) {
            return;
        }
        if (choreographer == null) {
            // UI thread (has a looper): every overlay call runs there
            choreographer = Choreographer.getInstance();
        }
        camFrameScheduled = true;
        choreographer.postFrameCallback(camFrameCallback);
    }

    private void stopCamFrames() {
        if (camFrameScheduled && choreographer != null) {
            choreographer.removeFrameCallback(camFrameCallback);
        }
        camFrameScheduled = false;
    }

    private void clearCamMotion() {
        camAccX = camAccY = 0f;
        camOutX = camOutY = 0f;
        camInX = camInY = 0f;
        camSpeed = 0f;
        camDriftPosX = camDriftNegX = camDriftPosY = camDriftNegY = 0;
    }

    /**
     * One display frame while the right button is down: sends a smoothed share of the
     * pending finger movement. Runs every frame for as long as the drag lasts.
     */
    private void camFrame(long frameTimeNanos) {
        if (destroyed || camPhase != CAM_DRAGGING) {
            return;
        }
        float dt = camLastFrameNanos == 0 ? 1f / 60f : (frameTimeNanos - camLastFrameNanos) / 1e9f;
        camLastFrameNanos = frameTimeNanos;
        // A late frame (or a refresh rate change) must not turn into one big step
        dt = Math.max(0.004f, Math.min(0.05f, dt));
        camLastDt = dt;

        float inSpeed = (float) Math.hypot(camInX, camInY) / dt;
        camInX = camInY = 0f;
        camSpeed += (inSpeed - camSpeed) * (1f - (float) Math.exp(-dt / CAM_SPEED_TAU_S));

        float k = 1f - (float) Math.exp(-dt / CAM_SMOOTH_TAU_S);
        float sx = camAccX * k, sy = camAccY * k;
        float pending = (float) Math.hypot(camAccX, camAccY);
        float limit = Math.max(CAM_MIN_STEP, Math.max(CAM_CATCHUP * camSpeed * dt,
                pending * (1f - (float) Math.exp(-dt / CAM_DRAIN_TAU_S))));
        float step = (float) Math.hypot(sx, sy);
        if (step > limit) {
            sx *= limit / step;
            sy *= limit / step;
        }
        camAccX -= sx;
        camAccY -= sy;
        camOutX += sx;
        camOutY += sy;
        sendCamCounts(true);

        if (camPhase == CAM_DRAGGING && camSpeed < CAM_LULL_SPEED
                && Math.hypot(camAccX, camAccY) < 1f && Math.hypot(camOutX, camOutY) < 1f
                && (Math.max(camDriftPosX, camDriftNegX) >= CAM_LULL_USED * CAM_DRIFT_X
                    || Math.max(camDriftPosY, camDriftNegY) >= CAM_LULL_USED * CAM_DRIFT_Y)) {
            // The finger rests and the cursor has drifted a fair way: re-park now, while
            // nothing turns, so the next swipe has the whole drift limit and no stop in it
            startRepark(true);
            return;
        }
        if (camPhase == CAM_DRAGGING) {
            scheduleCamFrame();
        }
    }

    /**
     * Sends the whole counts of camOut (the fraction stays for the next frame), but never more
     * than the cursor may drift in each direction. When that limit stops the movement, what
     * could not be sent goes back to the pending movement and, if asked, the cursor is
     * re-parked (button up here, park, button down again; the rest is sent after that).
     */
    private void sendCamCounts(boolean reparkWhenBlocked) {
        int wantX = (int) camOutX; // toward zero
        int wantY = (int) camOutY;
        int nx = wantX > 0 ? Math.min(wantX, Math.max(0, CAM_DRIFT_X - camDriftPosX))
                : Math.max(wantX, -Math.max(0, CAM_DRIFT_X - camDriftNegX));
        int ny = wantY > 0 ? Math.min(wantY, Math.max(0, CAM_DRIFT_Y - camDriftPosY))
                : Math.max(wantY, -Math.max(0, CAM_DRIFT_Y - camDriftNegY));
        if (nx != 0 || ny != 0) {
            camOutX -= nx;
            camOutY -= ny;
            if (nx > 0) {
                camDriftPosX += nx;
            }
            else {
                camDriftNegX -= nx;
            }
            if (ny > 0) {
                camDriftPosY += ny;
            }
            else {
                camDriftNegY -= ny;
            }
            sink.mouseMove((short) nx, (short) ny);
        }

        if (nx != wantX || ny != wantY) {
            camAccX += camOutX;
            camAccY += camOutY;
            camOutX = camOutY = 0f;
            if (reparkWhenBlocked) {
                // The cursor went as far as allowed and may be near a window: release the
                // button here, then re-park the cursor and press again
                startRepark(false);
            }
        }
    }

    /** Right button up here; the cursor is parked again a moment later (camStep). */
    private void startRepark(boolean lull) {
        stopCamFrames();
        sink.mouseButton(MouseButtonPacket.BUTTON_RIGHT, false);
        camRmbDown = false;
        camLullRepark = lull;
        camPhase = CAM_RECENTER_UP;
        handler.postDelayed(camStepRunnable, CAM_REPARK_RELEASE_MS);
    }

    /**
     * Ends the drag: releases the right button at once and puts the cursor back a little
     * later. Safe to call at any time (finger up, release all, edit mode, hide...).
     */
    private void cameraEnd() {
        handler.removeCallbacks(camStepRunnable);
        stopCamFrames();
        if (camRmbDown && camPhase == CAM_DRAGGING && cameraInputAllowed()) {
            // Finger up: the little the smoothing still holds (about a frame) goes out before
            // the release, at most one catch-up step; a bigger backlog is dropped, no jump
            float limit = Math.max(CAM_MIN_STEP, CAM_CATCHUP * camSpeed * camLastDt);
            float sx = camAccX, sy = camAccY;
            float step = (float) Math.hypot(sx, sy);
            if (step > limit) {
                sx *= limit / step;
                sy *= limit / step;
            }
            camOutX += sx;
            camOutY += sy;
            camAccX = camAccY = 0f;
            sendCamCounts(false);
        }
        if (camRmbDown) {
            camRmbDown = false;
            sink.mouseButton(MouseButtonPacket.BUTTON_RIGHT, false);
        }
        camView = null;
        camPhase = CAM_IDLE;
        clearCamMotion();
        if (camCursorParked && !destroyed) {
            // After the release, so the game handles the release on the park point
            handler.removeCallbacks(camRestoreRunnable);
            handler.postDelayed(camRestoreRunnable, CAM_RELEASE_DELAY_MS);
        }
    }

    // ------------------------------------------------------------------ release

    /**
     * Sends KEY_UP for every held key and latched modifier. Call on stop, PiP,
     * focus loss and connection end so no key stays stuck on the PC.
     */
    public void releaseAll() {
        // Camera pad: right mouse button up first (the cursor goes back a little later)
        cameraEnd();

        for (Runnable r : pendingKeyUps.values()) {
            handler.removeCallbacks(r);
        }
        pendingKeyUps.clear();

        // Normal keys first, modifiers last
        Iterator<Integer> it = heldVks.iterator();
        List<Integer> mods = new ArrayList<>();
        while (it.hasNext()) {
            int vk = it.next();
            if (isModifierVk(vk)) {
                mods.add(vk);
            }
            else {
                sink.key(vk, false, hostMods());
            }
            it.remove();
        }
        for (int vk : mods) {
            // Also for a suspended (already lifted) modifier: an extra KEY_UP is harmless
            sink.key(vk, false, (byte) 0);
        }
        latchedMods = 0;
        suspendedMods = 0;
        suspendedFor.clear();
        ctrlLocked = false;
        ctrlOneShotUsed = false;

        for (NineDKeyView v : views) {
            v.resetState();
        }
    }

    private static int clamp(int v, int min, int max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, v));
    }
}
