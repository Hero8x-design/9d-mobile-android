package com.limelight.binding.input.ninedkeys;

/**
 * 9D Mobile: where the on-screen 9D keys send their input (Game implements this).
 * All methods are called on the UI thread.
 */
public interface NineDKeySink {
    /**
     * @param vk        Windows virtual-key code (VK_*)
     * @param down      true = key down, false = key up
     * @param modifiers KeyboardPacket.MODIFIER_* bits that are held right now
     */
    void key(int vk, boolean down, byte modifiers);

    /** @param button MouseButtonPacket.BUTTON_* */
    void mouseButton(byte button, boolean down);

    /**
     * Relative mouse move (camera pad). Does not change the remembered cursor
     * position that {@link #restoreCursor()} goes back to.
     */
    void mouseMove(short dx, short dy);

    /**
     * Puts the PC cursor on a point of the video, given as fractions (0..1) of its
     * width and height. Not remembered as the user's cursor position.
     */
    void cursorTo(float fx, float fy);

    /** Puts the PC cursor back where the stream input last put it (if that is known). */
    void restoreCursor();

    void scroll(byte clicks);

    /** Shows / hides the Android soft keyboard */
    void toggleKeyboard();

    /** Switches the video between crop-to-fill and letterbox (saved) */
    void toggleFill();

    /** Opens the quit / leave dialog */
    void requestQuit();

    /**
     * Opens (or, while it is open, closes) the launcher's "Switch / open another client"
     * screen on the PC. The sink tells the overlay to hide / show the keys.
     */
    void switchClient();

    /**
     * Maps a point on the screen (MotionEvent raw coordinates) to the video, as fractions
     * (0..1, may be outside when the point is on the black bars) of its width and height.
     *
     * @param out receives {fx, fy}
     * @return false when the video size is not known yet
     */
    boolean videoFraction(float rawX, float rawY, float[] out);
}
