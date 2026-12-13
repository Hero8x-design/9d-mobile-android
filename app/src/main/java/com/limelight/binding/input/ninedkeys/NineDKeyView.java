package com.limelight.binding.input.ninedkeys;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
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
    // Camera stick: dead zone as a fraction of the radius
    private static final float STICK_DEADZONE = 0.18f;

    static final int DIR_LEFT = 1;
    static final int DIR_UP = 2;
    static final int DIR_RIGHT = 4;
    static final int DIR_DOWN = 8;

    final NineDKeySpec spec;
    private final NineDKeyOverlay overlay;
    private final String label;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrowPath = new Path();

    private final int colorRedDark, colorGold, colorText;
    private final float ringWidth;

    private int opacity = 70;
    private boolean pressedKey;
    private boolean latched;
    private boolean locked;
    private long downTime;

    // Camera stick state
    private int stickDirs;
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
        stickDirs = 0;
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
        boolean active = pressedKey || latched;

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
            drawStick(canvas, cx, cy, r, alpha);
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

    private void drawStick(Canvas canvas, float cx, float cy, float r, int alpha) {
        // Arrow marks at the 4 edges; lit when that arrow key is held
        float a = r * 0.16f;
        drawArrow(canvas, cx - r * 0.78f, cy, a, DIR_LEFT, alpha);
        drawArrow(canvas, cx + r * 0.78f, cy, a, DIR_RIGHT, alpha);
        drawArrow(canvas, cx, cy - r * 0.78f, a, DIR_UP, alpha);
        drawArrow(canvas, cx, cy + r * 0.78f, a, DIR_DOWN, alpha);

        float kx = knobActive ? knobX : cx;
        float ky = knobActive ? knobY : cy;
        float kr = r * 0.32f;
        fillPaint.setColor(colorGold);
        fillPaint.setAlpha(knobActive ? 230 : Math.max(alpha, 120));
        canvas.drawCircle(kx, ky, kr, fillPaint);

        if (!knobActive && label != null) {
            textPaint.setColor(colorText);
            setFittedSize(label, r * 0.22f, r * 1.2f);
            canvas.drawText(label, cx, cy + r * 0.55f, textPaint);
        }
    }

    private void drawArrow(Canvas canvas, float x, float y, float a, int dir, int alpha) {
        arrowPath.reset();
        switch (dir) {
            case DIR_LEFT:
                arrowPath.moveTo(x - a, y); arrowPath.lineTo(x + a, y - a); arrowPath.lineTo(x + a, y + a);
                break;
            case DIR_RIGHT:
                arrowPath.moveTo(x + a, y); arrowPath.lineTo(x - a, y - a); arrowPath.lineTo(x - a, y + a);
                break;
            case DIR_UP:
                arrowPath.moveTo(x, y - a); arrowPath.lineTo(x - a, y + a); arrowPath.lineTo(x + a, y + a);
                break;
            default:
                arrowPath.moveTo(x, y + a); arrowPath.lineTo(x - a, y - a); arrowPath.lineTo(x + a, y - a);
                break;
        }
        arrowPath.close();
        boolean lit = (stickDirs & dir) != 0;
        fillPaint.setColor(lit ? Color.WHITE : colorGold);
        fillPaint.setAlpha(lit ? 255 : Math.max(alpha, 150));
        canvas.drawPath(arrowPath, fillPaint);
    }

    // ------------------------------------------------------------------ touch

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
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
            case MotionEvent.ACTION_MOVE:
                if (spec.kind == NineDKeySpec.Kind.CAMERA_STICK) {
                    updateStick(e.getX(0), e.getY(0));
                }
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
            case CAMERA_STICK:
                knobActive = true;
                updateStick(e.getX(0), e.getY(0));
                break;
            case MENU_TOGGLE:
            case EDIT_TOGGLE:
            case KEYBOARD_TOGGLE:
            case FILL_TOGGLE:
            case QUIT:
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
            case CAMERA_STICK:
                knobActive = false;
                setStickDirs(0);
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
        }
        invalidate();
    }

    private void updateStick(float x, float y) {
        float w = getWidth(), h = getHeight();
        float r = Math.min(w, h) / 2f;
        float dx = x - w / 2f, dy = y - h / 2f;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);

        // Keep the knob inside the stick
        if (dist > r && dist > 0) {
            knobX = w / 2f + dx * r / dist;
            knobY = h / 2f + dy * r / dist;
        }
        else {
            knobX = x;
            knobY = y;
        }

        int dirs = 0;
        if (r > 0 && dist >= r * STICK_DEADZONE) {
            // 8 sectors of 45 degrees, 0 = right, counter-clockwise (screen y points down)
            double angle = Math.toDegrees(Math.atan2(-dy, dx));
            int sector = (int) Math.round(angle / 45.0);
            sector = ((sector % 8) + 8) % 8;
            switch (sector) {
                case 0: dirs = DIR_RIGHT; break;
                case 1: dirs = DIR_RIGHT | DIR_UP; break;
                case 2: dirs = DIR_UP; break;
                case 3: dirs = DIR_LEFT | DIR_UP; break;
                case 4: dirs = DIR_LEFT; break;
                case 5: dirs = DIR_LEFT | DIR_DOWN; break;
                case 6: dirs = DIR_DOWN; break;
                default: dirs = DIR_RIGHT | DIR_DOWN; break;
            }
        }
        setStickDirs(dirs);
        invalidate();
    }

    private void setStickDirs(int dirs) {
        if (dirs != stickDirs) {
            int old = stickDirs;
            stickDirs = dirs;
            overlay.stickChanged(old, dirs);
        }
    }
}
