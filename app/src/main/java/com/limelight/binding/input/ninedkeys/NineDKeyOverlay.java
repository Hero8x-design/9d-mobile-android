package com.limelight.binding.input.ninedkeys;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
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

        List<NineDKeySpec> specs = NineDKeyDefaults.create(w / (float) h);
        for (NineDKeySpec spec : specs) {
            NineDKeyView view = new NineDKeyView(context, this, spec);
            view.setOpacity(opacity);

            // Default position, replaced by the saved one if there is a valid one
            float fx = spec.x, fy = spec.y, fs = spec.size;
            float[] saved = loadPosition(spec.id);
            if (saved != null) {
                fx = saved[0];
                fy = saved[1];
                fs = saved[2];
            }

            int size = clamp(Math.round(fs * h), 1, Math.min(w, h));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
            lp.leftMargin = clamp(Math.round(fx * w), 0, w - size);
            lp.topMargin = clamp(Math.round(fy * h), 0, h - size);
            parent.addView(view, lp);
            views.add(view);

            // Keep the modifier keys looking latched after a re-layout
            if (spec.kind == NineDKeySpec.Kind.LATCH_MOD && (latchedMods & spec.modBit) != 0) {
                view.setLatched(true, spec.modBit == KeyboardPacket.MODIFIER_CTRL && ctrlLocked);
            }
        }

        // The edit bar goes last so it is drawn above the keys
        if (editBar != null) {
            parent.removeView(editBar);
        }
        editBar = createEditBar();
        parent.addView(editBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        applyVisibility();
    }

    // ------------------------------------------------------------------ persistence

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
        prefs.edit().clear().putBoolean(PREF_MENU_OPEN, menuOpen).apply();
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
        editTarget = null;
    }

    private void applyVisibility() {
        for (NineDKeyView v : views) {
            // Menu keys are forced visible while editing so they can be placed
            boolean visible = shown && (v.spec.group == NineDKeySpec.GROUP_ALWAYS || menuOpen || editing);
            v.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (editBar != null) {
            editBar.setVisibility(shown && editing ? View.VISIBLE : View.GONE);
        }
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
        camCursorParked = false;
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
    /** Path length in counts (each count adds, whatever its direction) sent since the last
     *  press before the cursor is re-parked; same values as iOS */
    private static final int CAM_DRIFT_X = 200;
    private static final int CAM_DRIFT_Y = 80;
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
    /** Movement not sent yet, in counts (the fraction is kept for the next send) */
    private float camAccX, camAccY;
    /** Path length of the counts sent since the right button was last pressed */
    private int camDriftX, camDriftY;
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
        camAccX += (x - camLastX) * camCountsPerPx;
        camAccY += (y - camLastY) * camCountsPerPx;
        camLastX = x;
        camLastY = y;

        switch (camPhase) {
            case CAM_TRACKING: {
                float density = context.getResources().getDisplayMetrics().density;
                float dx = x - camStartX, dy = y - camStartY;
                float startPx = CAM_START_DP * (density > 0 ? density : 1f);
                if (dx * dx + dy * dy >= startPx * startPx) {
                    // Start: park the cursor, press the button a little later. The movement
                    // so far stays in camAcc and is sent right after the press.
                    handler.removeCallbacks(camRestoreRunnable);
                    parkCursor();
                    camPhase = CAM_ARMING;
                    handler.postDelayed(camStepRunnable, CAM_PRESS_DELAY_MS);
                }
                break;
            }
            case CAM_DRAGGING:
                cameraFlush();
                break;
            case CAM_PAUSED:
                // Nothing is sent for the movement while the stream had a finger; once it
                // is free, start over as a new drag from here (small threshold again)
                camAccX = camAccY = 0f;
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
        if (camRmbDown) {
            // Queued before anything the stream sends for this finger
            camRmbDown = false;
            sink.mouseButton(MouseButtonPacket.BUTTON_RIGHT, false);
        }
        camPhase = CAM_PAUSED;
        camAccX = camAccY = 0f;
        camDriftX = camDriftY = 0;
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
                sink.mouseButton(MouseButtonPacket.BUTTON_RIGHT, true);
                camRmbDown = true;
                camLastPressIdx = camParkIdx;
                camDriftX = camDriftY = 0;
                camPhase = CAM_DRAGGING;
                cameraFlush();
                break;
            case CAM_RECENTER_UP:
                parkCursor();
                camPhase = CAM_RECENTER_PARKED;
                handler.postDelayed(camStepRunnable, CAM_PRESS_DELAY_MS);
                break;
            default:
                break;
        }
    }

    /**
     * Sends the whole counts of the pending movement (right button is down), at most one
     * packet per touch event, but never more than the cursor may drift; when that limit
     * stops the movement the cursor is re-parked and the rest is sent after that.
     */
    private void cameraFlush() {
        int wantX = Math.round(camAccX);
        int wantY = Math.round(camAccY);
        // Room left on each axis counts the path length (motion back gives no room back):
        // Windows pointer acceleration moves the cursor further than the counts (same as iOS)
        int roomX = Math.max(0, CAM_DRIFT_X - camDriftX);
        int roomY = Math.max(0, CAM_DRIFT_Y - camDriftY);
        int nx = clamp(wantX, -roomX, roomX);
        int ny = clamp(wantY, -roomY, roomY);
        if (nx != 0 || ny != 0) {
            // The fraction (and anything over the drift limit) stays for the next send
            camAccX -= nx;
            camAccY -= ny;
            camDriftX += Math.abs(nx);
            camDriftY += Math.abs(ny);
            sink.mouseMove((short) nx, (short) ny);
        }

        if (nx != wantX || ny != wantY) {
            // The cursor went as far as allowed and may be near a window: release the
            // button here, then re-park the cursor and press again
            sink.mouseButton(MouseButtonPacket.BUTTON_RIGHT, false);
            camRmbDown = false;
            camPhase = CAM_RECENTER_UP;
            handler.postDelayed(camStepRunnable, CAM_RELEASE_DELAY_MS);
        }
    }

    /**
     * Ends the drag: releases the right button at once and puts the cursor back a little
     * later. Safe to call at any time (finger up, release all, edit mode, hide...).
     */
    private void cameraEnd() {
        handler.removeCallbacks(camStepRunnable);
        if (camRmbDown) {
            camRmbDown = false;
            sink.mouseButton(MouseButtonPacket.BUTTON_RIGHT, false);
        }
        camView = null;
        camPhase = CAM_IDLE;
        camAccX = camAccY = 0f;
        camDriftX = camDriftY = 0;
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
