package com.limelight.binding.input.ninedkeys;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import com.limelight.R;

/**
 * 9D Mobile: one round on-screen key. Input logic lives in {@link NineDKeyOverlay};
 * this view only draws itself and turns touches into overlay calls.
 */
@SuppressLint("ViewConstructor")
public class NineDKeyView extends View {
    final NineDKeySpec spec;
    private final NineDKeyOverlay overlay;
    private final String label;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final int colorRedDark, colorGold, colorText;
    private final float ringWidth;

    private int opacity = 70;
    private boolean pressedKey;
    private boolean latched;
    private boolean locked;
    private long downTime;

    // Camera pad: the finger that drags it (pointer id, -1 = none) and where it is,
    // for the dot drawn under the finger
    private int camPointerId = -1;
    private float knobX, knobY;
    private boolean knobActive;

    public NineDKeyView(Context context, NineDKeyOverlay overlay, NineDKeySpec spec) {
        super(context);
        this.overlay = overlay;
        this.spec = spec;
        this.label = spec.labelRes != 0 ? context.getString(spec.labelRes) : null;

        colorRedDark = context.getResources().getColor(R.color.nd_red_dark);
        colorGold = context.getResources().getColor(R.color.nd_gold);
        colorText = context.getResources().getColor(R.color.nd_text);
        ringWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2,
                context.getResources().getDisplayMetrics());

        fillPaint.setStyle(Paint.Style.FILL);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(ringWidth);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        editPaint.setStyle(Paint.Style.STROKE);
        editPaint.setStrokeWidth(ringWidth);
        editPaint.setColor(Color.rgb(0x4C, 0xD9, 0x64));
        editPaint.setPathEffect(new DashPathEffect(new float[]{ringWidth * 3, ringWidth * 2}, 0));

        setFocusable(false);
        setSoundEffectsEnabled(false);
    }

    void setOpacity(int opacity) {
        this.opacity = opacity;
        invalidate();
    }

    boolean isPressedKey() {
        return pressedKey;
    }

    long getDownTime() {
        return downTime;
    }

    void setLatched(boolean latched, boolean locked) {
        this.latched = latched;
        this.locked = locked;
        invalidate();
    }

    /** Clears all touch state without sending anything (the overlay releases keys itself). */
    void resetState() {
        pressedKey = false;
        latched = false;
        locked = false;
        // The finger may stay on the camera pad, but it no longer drags (a new touch is needed)
        camPointerId = -1;
        knobActive = false;
        invalidate();
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) / 2f - ringWidth;
        if (r <= 0) {
            return;
        }

        int alpha = Math.round(opacity * 2.55f);
        boolean active = pressedKey || latched || knobActive;

        // Body
        fillPaint.setColor(active ? colorGold : colorRedDark);
        fillPaint.setAlpha(active ? Math.max(alpha, 200) : alpha);
        canvas.drawCircle(cx, cy, r, fillPaint);

        // Gold ring (thicker when a modifier is locked)
        ringPaint.setColor(locked ? Color.WHITE : colorGold);
        ringPaint.setAlpha(Math.max(alpha, 150));
        ringPaint.setStrokeWidth(locked ? ringWidth * 2 : ringWidth);
        canvas.drawCircle(cx, cy, r, ringPaint);

        if (spec.kind == NineDKeySpec.Kind.CAMERA_STICK) {
            drawCameraPad(canvas, cx, cy, r, active);
        }
        else {
            drawLabels(canvas, cx, cy, w, active);
        }

        if (overlay.isEditing()) {
            canvas.drawCircle(cx, cy, r, editPaint);
            // Resize handle at the bottom-right
            fillPaint.setColor(editPaint.getColor());
            fillPaint.setAlpha(255);
            canvas.drawCircle(w * 0.85f, h * 0.85f, Math.max(ringWidth * 2.5f, w * 0.07f), fillPaint);
        }
    }

    private void drawLabels(Canvas canvas, float cx, float cy, float w, boolean active) {
        textPaint.setColor(active ? colorRedDark : colorText);
        textPaint.setAlpha(255);
        float maxTextW = w * 0.84f;

        if (label != null) {
            setFittedSize(label, w * 0.22f, maxTextW);
            canvas.drawText(label, cx, cy - (textPaint.descent() + textPaint.ascent()) / 2f - w * 0.04f, textPaint);
            if (spec.hint != null && !spec.hint.isEmpty() && canDraw(spec.hint)) {
                textPaint.setColor(active ? colorRedDark : colorGold);
                setFittedSize(spec.hint, w * 0.14f, maxTextW * 0.8f);
                canvas.drawText(spec.hint, cx, cy + w * 0.26f, textPaint);
            }
        }
        else if (spec.hint != null) {
            setFittedSize(spec.hint, w * 0.34f, maxTextW);
            canvas.drawText(spec.hint, cx, cy - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
        }
    }

    /**
     * Symbol hints (⌨ ⛶ ⏻) are skipped when the font has no glyph for them.
     * hasGlyph() is false for multi-char strings like "Esc", so check each non-ASCII char alone.
     */
    private boolean canDraw(String text) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int n = Character.charCount(cp);
            if (cp > 0x7F && !textPaint.hasGlyph(text.substring(i, i + n))) {
                return false;
            }
            i += n;
        }
        return true;
    }

    private void setFittedSize(String text, float size, float maxWidth) {
        textPaint.setTextSize(size);
        float tw = textPaint.measureText(text);
        if (tw > maxWidth && tw > 0) {
            textPaint.setTextSize(size * maxWidth / tw);
        }
    }

    /** Camera pad: a plain round pad with its label (no arrows); a dot follows the finger. */
    private void drawCameraPad(Canvas canvas, float cx, float cy, float r, boolean active) {
        if (label != null) {
            textPaint.setColor(active ? colorRedDark : colorText);
            textPaint.setAlpha(255);
            setFittedSize(label, r * 0.34f, r * 1.5f);
            canvas.drawText(label, cx, cy - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
        }

        if (knobActive) {
            // Keep the dot inside the pad even when the finger drags outside it
            float dx = knobX - cx, dy = knobY - cy;
            float dist = (float) Math.sqrt(dx * dx + dy * dy);
            float kr = r * 0.18f;
            float max = r - kr;
            float kx = knobX, ky = knobY;
            if (dist > max && dist > 0) {
                kx = cx + dx * max / dist;
                ky = cy + dy * max / dist;
            }
            fillPaint.setColor(Color.WHITE);
            fillPaint.setAlpha(170);
            canvas.drawCircle(kx, ky, kr, fillPaint);
        }
    }

    // ------------------------------------------------------------------ touch

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (spec.kind == NineDKeySpec.Kind.CAMERA_STICK && !overlay.isEditing()) {
            onCameraTouch(e);
            return true;
        }

        // Only the first finger on this key counts (same rule as VirtualControllerElement).
        // Extra fingers on the same key are swallowed.
        if (e.getActionIndex() != 0) {
            return true;
        }

        if (overlay.isEditing()) {
            overlay.onEditTouch(this, e);
            return true;
        }

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downTime = SystemClock.uptimeMillis();
                onDown(e);
                break;
            case MotionEvent.ACTION_UP:
                onUp(false);
                break;
            case MotionEvent.ACTION_CANCEL:
                onUp(true);
                break;
            default:
                break;
        }

        // Never let the touch fall through to the stream
        return true;
    }

    private void onDown(MotionEvent e) {
        switch (spec.kind) {
            case TAP:
            case HOLD:
                pressedKey = true;
                overlay.keyDown(spec);
                break;
            case LATCH_MOD:
                pressedKey = true;
                overlay.modifierDown(this);
                break;
            case MENU_TOGGLE:
            case EDIT_TOGGLE:
            case KEYBOARD_TOGGLE:
            case FILL_TOGGLE:
            case QUIT:
            case CLIENT_SWITCH:
                pressedKey = true;
                break;
        }
        invalidate();
    }

    private void onUp(boolean cancelled) {
        boolean wasPressed = pressedKey;
        pressedKey = false;

        switch (spec.kind) {
            case TAP:
            case HOLD:
                if (wasPressed) {
                    overlay.keyUp(spec, downTime);
                }
                break;
            case LATCH_MOD:
                if (wasPressed) {
                    overlay.modifierUp(this, SystemClock.uptimeMillis() - downTime);
                }
                break;
            case MENU_TOGGLE:
                if (wasPressed && !cancelled) {
                    overlay.toggleMenu();
                }
                break;
            case EDIT_TOGGLE:
                if (wasPressed && !cancelled) {
                    overlay.setEditing(true);
                }
                break;
            case KEYBOARD_TOGGLE:
                if (wasPressed && !cancelled) {
                    overlay.toggleKeyboard();
                }
                break;
            case FILL_TOGGLE:
                if (wasPressed && !cancelled) {
                    overlay.toggleFill();
                }
                break;
            case QUIT:
                if (wasPressed && !cancelled) {
                    overlay.requestQuit();
                }
                break;
            case CLIENT_SWITCH:
                if (wasPressed && !cancelled) {
                    overlay.requestClientSwitch();
                }
                break;
        }
        invalidate();
    }

    // ------------------------------------------------------------------ camera pad

    /**
     * Camera pad = right mouse button drag on the PC. Only the first finger on the pad
     * drags (followed by pointer id, so another finger on the pad never takes over);
     * the finger may leave the pad while it drags. The overlay sends the mouse input.
     */
    private void onCameraTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downTime = SystemClock.uptimeMillis();
                camPointerId = e.getPointerId(0);
                knobActive = true;
                knobX = e.getX(0);
                knobY = e.getY(0);
                overlay.cameraDown(this, knobX, knobY);
                invalidate();
                break;

            case MotionEvent.ACTION_MOVE: {
                if (camPointerId < 0) {
                    break;
                }
                int index = e.findPointerIndex(camPointerId);
                if (index < 0) {
                    break;
                }
                knobX = e.getX(index);
                knobY = e.getY(index);
                // One send per touch event: the latest position covers the batched ones
                overlay.cameraMove(this, knobX, knobY);
                invalidate();
                break;
            }

            case MotionEvent.ACTION_POINTER_UP:
                if (camPointerId >= 0 && e.getPointerId(e.getActionIndex()) == camPointerId) {
                    endCameraTouch();
                }
                break;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                endCameraTouch();
                break;

            default:
                break;
        }
    }

    private void endCameraTouch() {
        boolean dragging = camPointerId >= 0;
        camPointerId = -1;
        knobActive = false;
        if (dragging) {
            overlay.cameraUp(this);
        }
        invalidate();
    }
}
