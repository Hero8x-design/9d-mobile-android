package com.limelight.binding.input.ninedkeys;

/**
 * 9D Mobile: default definition of one on-screen 9D key (immutable).
 * Positions are fractions so they work on every screen size:
 * x = left edge / overlay width, y = top edge / overlay height,
 * size = diameter / overlay height.
 */
public final class NineDKeySpec {
    public enum Kind {
        /** Short press = key down + key up */
        TAP,
        /** Key stays down while the finger is down (e.g. zoom) */
        HOLD,
        /** Ctrl / Alt / Shift latch that is combined with the next key or a tap on the stream */
        LATCH_MOD,
        /** Camera pad: dragging on it = right mouse button drag on the PC (turns the camera) */
        CAMERA_STICK,
        /** Shows / hides the group 1 keys */
        MENU_TOGGLE,
        /** Enters / leaves layout edit mode */
        EDIT_TOGGLE,
        /** Shows / hides the Android soft keyboard */
        KEYBOARD_TOGGLE,
        /** Switches the video between crop-to-fill and letterbox */
        FILL_TOGGLE,
        /** Opens the quit / leave dialog */
        QUIT,
        /** Opens / closes the launcher's "Switch client" screen on the PC (sends VK_F24) */
        CLIENT_SWITCH
    }

    /** Keys of this group are always shown */
    public static final int GROUP_ALWAYS = 0;
    /** Keys of this group are shown only while the menu (☰) is open */
    public static final int GROUP_MENU = 1;

    public final int id;
    /** String resource of the big label, 0 = show the hint big instead */
    public final int labelRes;
    /** Key name shown small under the label (or big when there is no label) */
    public final String hint;
    public final int vk;
    public final Kind kind;
    public final int group;
    public final float x, y, size;
    /** KeyboardPacket.MODIFIER_* bit, only for LATCH_MOD */
    public final byte modBit;

    public NineDKeySpec(int id, int labelRes, String hint, int vk, Kind kind, int group,
                        float x, float y, float size, byte modBit) {
        this.id = id;
        this.labelRes = labelRes;
        this.hint = hint;
        this.vk = vk;
        this.kind = kind;
        this.group = group;
        this.x = x;
        this.y = y;
        this.size = size;
        this.modBit = modBit;
    }

    /** True for keys that send a VK when pressed (TAP / HOLD) */
    public boolean sendsKey() {
        return kind == Kind.TAP || kind == Kind.HOLD;
    }
}
