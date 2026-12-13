package com.limelight.binding.input.ninedkeys;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import com.limelight.nvstream.input.KeyboardPacket;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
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

    // Input state
    private final Set<Integer> heldVks = new LinkedHashSet<>();
    private final List<Runnable> pendingKeyUps = new ArrayList<>();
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
    }

    // ------------------------------------------------------------------ layout

    /** (Re)builds all key views for the current parent size. */
    public void refreshLayout() {
        if (destroyed) {
            return;
        }
        removeViews();

        final int w = parent.getWidth();
        final int h = parent.getHeight();
        if (w <= 0 || h <= 0) {
            // Not laid out yet: build after the first layout pass
            waitForLayout();
            return;
        }

        List<NineDKeySpec> specs = NineDKeyDefaults.create(w / (float) h);
        for (NineDKeySpec spec : specs) {
            NineDKeyView view = new NineDKeyView(context, this, spec);
            view.setOpacity(opacity);

            int size = Math.max(1, Math.round(spec.size * h));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
            lp.leftMargin = clamp(Math.round(spec.x * w), 0, w - size);
            lp.topMargin = clamp(Math.round(spec.y * h), 0, h - size);
            parent.addView(view, lp);
            views.add(view);

            // Keep the modifier keys looking latched after a re-layout
            if (spec.kind == NineDKeySpec.Kind.LATCH_MOD && (latchedMods & spec.modBit) != 0) {
                view.setLatched(true, spec.modBit == KeyboardPacket.MODIFIER_CTRL && ctrlLocked);
            }
        }

        applyVisibility();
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
    }

    private void applyVisibility() {
        for (NineDKeyView v : views) {
            boolean visible = shown && (v.spec.group == NineDKeySpec.GROUP_ALWAYS || menuOpen);
            v.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    public void show() {
        shown = true;
        applyVisibility();
    }

    /** Hides the keys and releases everything that is held. */
    public void hide() {
        releaseAll();
        shown = false;
        applyVisibility();
    }

    public void setOpacity(int opacity) {
        this.opacity = opacity;
        for (NineDKeyView v : views) {
            v.setOpacity(opacity);
        }
    }

    public boolean isEditing() {
        return false;
    }

    public void destroy() {
        releaseAll();
        removeLayoutListener();
        removeViews();
        destroyed = true;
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

    void setEditing(boolean editing) {
        // Edit mode comes in a later step
    }

    void onEditTouch(NineDKeyView view, android.view.MotionEvent e) {
    }

    // ------------------------------------------------------------------ keys

    void keyDown(NineDKeySpec spec) {
        if (spec.vk == 0 || heldVks.contains(spec.vk)) {
            return;
        }
        heldVks.add(spec.vk);
        sink.key(spec.vk, true, latchedMods);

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
                    pendingKeyUps.remove(this);
                    finishKeyUp(vk);
                }
            };
            pendingKeyUps.add(r);
            handler.postDelayed(r, MIN_HOLD_MS - held);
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
            sink.key(vk, false, latchedMods);
        }
    }

    private boolean anyNonModifierHeld() {
        for (int vk : heldVks) {
            // Modifiers and the camera arrows do not keep a one-shot Ctrl alive
            boolean isArrow = vk >= NineDKeyDefaults.VK_LEFT && vk <= NineDKeyDefaults.VK_DOWN;
            if (vk != NineDKeyDefaults.VK_LCONTROL && vk != NineDKeyDefaults.VK_LMENU && !isArrow) {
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
        sink.key(spec.vk, true, latchedMods);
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
        if (heldVks.remove(vk)) {
            sink.key(vk, false, latchedMods);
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
                return 0xA0; // VK_LSHIFT
            default:
                return 0;
        }
    }

    // ------------------------------------------------------------------ camera stick

    void stickChanged(int oldDirs, int newDirs) {
        int[] dirs = {NineDKeyView.DIR_LEFT, NineDKeyView.DIR_UP, NineDKeyView.DIR_RIGHT, NineDKeyView.DIR_DOWN};
        int[] vks = {NineDKeyDefaults.VK_LEFT, NineDKeyDefaults.VK_UP, NineDKeyDefaults.VK_RIGHT, NineDKeyDefaults.VK_DOWN};

        // Releases first, then presses, so diagonals change cleanly
        for (int i = 0; i < dirs.length; i++) {
            if ((oldDirs & dirs[i]) != 0 && (newDirs & dirs[i]) == 0) {
                sendKeyUpNow(vks[i]);
            }
        }
        for (int i = 0; i < dirs.length; i++) {
            if ((oldDirs & dirs[i]) == 0 && (newDirs & dirs[i]) != 0 && !heldVks.contains(vks[i])) {
                heldVks.add(vks[i]);
                sink.key(vks[i], true, latchedMods);
            }
        }
    }

    // ------------------------------------------------------------------ release

    /**
     * Sends KEY_UP for every held key and latched modifier. Call on stop, PiP,
     * focus loss and connection end so no key stays stuck on the PC.
     */
    public void releaseAll() {
        for (Runnable r : pendingKeyUps) {
            handler.removeCallbacks(r);
        }
        pendingKeyUps.clear();

        // Normal keys first, modifiers last
        Iterator<Integer> it = heldVks.iterator();
        List<Integer> mods = new ArrayList<>();
        while (it.hasNext()) {
            int vk = it.next();
            if (vk == NineDKeyDefaults.VK_LCONTROL || vk == NineDKeyDefaults.VK_LMENU || vk == 0xA0) {
                mods.add(vk);
            }
            else {
                sink.key(vk, false, latchedMods);
            }
            it.remove();
        }
        latchedMods = 0;
        for (int vk : mods) {
            sink.key(vk, false, (byte) 0);
        }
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
