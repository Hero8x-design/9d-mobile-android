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

    void mouseMove(short dx, short dy);

    void scroll(byte clicks);

    /** Shows / hides the Android soft keyboard */
    void toggleKeyboard();

    /** Switches the video between crop-to-fill and letterbox (saved) */
    void toggleFill();

    /** Opens the quit / leave dialog */
    void requestQuit();
}
