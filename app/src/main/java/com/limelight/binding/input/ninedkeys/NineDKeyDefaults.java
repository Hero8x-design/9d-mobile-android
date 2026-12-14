package com.limelight.binding.input.ninedkeys;

import com.limelight.R;
import com.limelight.nvstream.input.KeyboardPacket;

import java.util.ArrayList;
import java.util.List;

import static com.limelight.binding.input.ninedkeys.NineDKeySpec.GROUP_ALWAYS;
import static com.limelight.binding.input.ninedkeys.NineDKeySpec.GROUP_MENU;
import static com.limelight.binding.input.ninedkeys.NineDKeySpec.Kind;

/**
 * 9D Mobile: default layout of the on-screen 9D keys (landscape).
 * Values come from the design table (section 1.4): x, y in % of the overlay
 * width/height (top-left corner), s = diameter in % of the overlay height.
 */
public final class NineDKeyDefaults {
    // Windows virtual-key codes used by Cuu Long Tranh Ba
    public static final int VK_TAB = 0x09;
    public static final int VK_RETURN = 0x0D;
    public static final int VK_ESCAPE = 0x1B;
    public static final int VK_SPACE = 0x20;
    public static final int VK_END = 0x23;
    public static final int VK_HOME = 0x24;
    public static final int VK_LEFT = 0x25;
    public static final int VK_UP = 0x26;
    public static final int VK_RIGHT = 0x27;
    public static final int VK_DOWN = 0x28;
    public static final int VK_F2 = 0x71;
    public static final int VK_F5 = 0x74;
    public static final int VK_F11 = 0x7A;
    public static final int VK_F12 = 0x7B;
    public static final int VK_LCONTROL = 0xA2;
    public static final int VK_LMENU = 0xA4;   // left Alt
    public static final int VK_OEM_3 = 0xC0;   // ` ~
    public static final int VK_OEM_6 = 0xDD;   // ] }

    public static final int ID_EDIT = 100;
    public static final int ID_MENU = 101;
    public static final int ID_CLIENT = 124;
    /**
     * Keys whose saved places are dropped once when coming from layout version 1 (1.2.1):
     * the left column (Gần / Xa moved above Thoát / Chat, the Camera pad lower) and the top
     * line (the new Client key goes left of ⏻), so no new default lands on an old saved place.
     */
    public static final int[] RESET_IN_LAYOUT_2 = {ID_EDIT, ID_MENU, 102, 103, 104, 105, 106, 121, 122, 123};
    public static final int LAYOUT_VERSION = 2;

    // Size of the small menu keys (fraction of the overlay height)
    private static final float MENU_KEY_SIZE = 0.08f;
    // x of the edit key, line spacing of the menu rows, right edge of the menu area (all in %)
    private static final float EDIT_X = 24f;
    private static final float MENU_LINE_STEP = 10f;
    private static final float MENU_RIGHT_LIMIT = 91f;

    private NineDKeyDefaults() {}

    private static NineDKeySpec k(int id, int labelRes, String hint, int vk, Kind kind, int group,
                                  float xPct, float yPct, float sPct) {
        return new NineDKeySpec(id, labelRes, hint, vk, kind, group,
                xPct / 100f, yPct / 100f, sPct / 100f, (byte) 0);
    }

    private static NineDKeySpec mod(int id, int labelRes, String hint, int vk, byte modBit,
                                    float xPct, float yPct, float sPct) {
        return new NineDKeySpec(id, labelRes, hint, vk, Kind.LATCH_MOD, GROUP_ALWAYS,
                xPct / 100f, yPct / 100f, sPct / 100f, modBit);
    }

    /**
     * @param aspect overlay width / height, used to space the menu rows so
     *               keys do not overlap on wide or squarish screens
     */
    public static List<NineDKeySpec> create(float aspect) {
        List<NineDKeySpec> list = new ArrayList<>();

        // Width of an 8%-high key in % of the overlay width, and the column step
        // (design: 4.2%, widened so keys do not overlap on squarish screens)
        float keyW = MENU_KEY_SIZE * 100f / (aspect > 0 ? aspect : 16f / 9f);
        float step = Math.max(4.2f, keyW * 1.1f);
        // Top line, left to right: Client, ⏻, ⛶, ⌨, ✎, ☰, then the menu keys. Design: ✎ at
        // 24%, the others one step apart. On squarish screens (wider keys) Client would start
        // left of the screen: the whole line is pushed right so it starts at 1%.
        float topStep = Math.max(5f, step);
        float shift = Math.max(0f, 1f - (EDIT_X - 4 * topStep));
        float editX = EDIT_X + shift;
        float menuToggleX = editX + Math.max(5f, step);
        float menuStartX = Math.max(34f, menuToggleX + step);
        // Columns that fit before the right-hand keys (B / Tab start at 92%)
        int columns = Math.max(1, (int) Math.floor((MENU_RIGHT_LIMIT - keyW - menuStartX) / step) + 1);

        // Always visible keys
        list.add(k(ID_EDIT, 0, "✎", 0, Kind.EDIT_TOGGLE, GROUP_ALWAYS, editX, 1, 8));
        list.add(k(ID_MENU, 0, "☰", 0, Kind.MENU_TOGGLE, GROUP_ALWAYS, menuToggleX, 1, 8));
        // Left column, top to bottom (1.2.1): Gần / Xa right above Thoát / Chat, then the
        // Camera pad. It starts below the top line (which ends at 9%), so the two never meet
        // whatever the screen shape; the pad ends at 79.5%.
        list.add(k(105, R.string.nd_key_zoom_in, "Home", VK_HOME, Kind.HOLD, GROUP_ALWAYS, 1, 11, 8));
        list.add(k(106, R.string.nd_key_zoom_out, "End", VK_END, Kind.HOLD, GROUP_ALWAYS, 1, 20.5f, 8));
        list.add(k(102, R.string.nd_key_esc, "Esc", VK_ESCAPE, Kind.TAP, GROUP_ALWAYS, 1, 30, 10));
        list.add(k(103, R.string.nd_key_chat, "Enter", VK_RETURN, Kind.TAP, GROUP_ALWAYS, 1, 41.5f, 10));
        list.add(k(104, R.string.nd_key_camera, "", 0, Kind.CAMERA_STICK, GROUP_ALWAYS, 1, 53.5f, 26));
        list.add(k(110, R.string.nd_key_pickup, "Space", VK_SPACE, Kind.TAP, GROUP_ALWAYS, 88, 72, 16));
        list.add(k(111, R.string.nd_key_attack, "A", 0x41, Kind.TAP, GROUP_ALWAYS, 80, 82, 13));
        list.add(k(112, 0, "1", 0x31, Kind.TAP, GROUP_ALWAYS, 73, 84, 11));
        list.add(k(113, 0, "2", 0x32, Kind.TAP, GROUP_ALWAYS, 73, 68, 11));
        list.add(k(114, 0, "3", 0x33, Kind.TAP, GROUP_ALWAYS, 79, 60, 11));
        list.add(k(115, 0, "4", 0x34, Kind.TAP, GROUP_ALWAYS, 86, 52, 11));
        list.add(k(116, 0, "5", 0x35, Kind.TAP, GROUP_ALWAYS, 92, 52, 11));
        list.add(k(117, R.string.nd_key_pk_mode, "Tab", VK_TAB, Kind.TAP, GROUP_ALWAYS, 92, 34, 10));
        list.add(mod(118, 0, "Ctrl", VK_LCONTROL, KeyboardPacket.MODIFIER_CTRL, 66, 88, 9));
        list.add(mod(119, R.string.nd_key_qinggong, "Alt", VK_LMENU, KeyboardPacket.MODIFIER_ALT, 66, 74, 9));
        list.add(k(120, R.string.nd_key_auto, "B", 0x42, Kind.TAP, GROUP_ALWAYS, 92, 18, 10));

        // Keyboard / fill / quit / client, left of ✎ on the top line (19%, 14%, 9%, 4% at 16:9).
        // Client (1.2.1) = the "Switch / open another client" menu entry as a key; it stays
        // visible while the PC's switch screen is open (a second tap closes that screen).
        list.add(k(121, R.string.nd_key_keyboard, "⌨", 0, Kind.KEYBOARD_TOGGLE, GROUP_ALWAYS,
                editX - topStep, 1, 8));
        list.add(k(122, R.string.nd_key_fill, "⛶", 0, Kind.FILL_TOGGLE, GROUP_ALWAYS,
                editX - 2 * topStep, 1, 8));
        list.add(k(123, R.string.nd_key_exit, "⏻", 0, Kind.QUIT, GROUP_ALWAYS,
                editX - 3 * topStep, 1, 8));
        list.add(k(ID_CLIENT, R.string.nd_key_client, "⇄", 0, Kind.CLIENT_SWITCH, GROUP_ALWAYS,
                editX - 4 * topStep, 1, 8));

        // Menu keys (group 1), x = menuStartX + i * step. Rows that do not fit
        // in "columns" keys wrap onto the next line (only on squarish screens).
        int[][] row1 = {
                {R.string.nd_key_bag, 0x49}, {R.string.nd_key_character, 0x43},
                {R.string.nd_key_skills, 0x53}, {R.string.nd_key_mastery, 0x44},
                {R.string.nd_key_quests, 0x51}, {R.string.nd_key_life_skill, 0x4C},
                {R.string.nd_key_minimap, 0x4D}, {R.string.nd_key_map, 0x4E},
                {0, VK_F11}, {R.string.nd_key_events, 0x48},
        };
        String[] row1Hints = {"I", "C", "S", "D", "Q", "L", "M", "N", "F11", "H"};

        int[][] row2 = {
                {R.string.nd_key_auto_set, 0x4B}, {R.string.nd_key_auto_run, VK_OEM_6},
                {R.string.nd_key_auto_config, 0x4A}, {R.string.nd_key_meditate, 0x50},
                {R.string.nd_key_swap_weapon, 0x57}, {R.string.nd_key_teleport, 0x45},
                {R.string.nd_key_buff, 0x54}, {R.string.nd_key_community, 0x56},
                {R.string.nd_key_hide_ui, VK_F5}, {R.string.nd_key_quit_game, VK_F12},
        };
        String[] row2Hints = {"K", "]", "J", "P", "W", "E", "T", "V", "F5", "F12"};

        int[][] row3 = {
                {0, 0x36}, {0, 0x37}, {0, 0x38}, {0, 0x39}, {0, 0x30},
                {R.string.nd_key_bar_swap, VK_OEM_3}, {0, VK_F2},
        };
        String[] row3Hints = {"6", "7", "8", "9", "0", "`", "F2"};

        // Ids stay 130.. in the same order whatever the wrapping (saved positions use them)
        int[] state = {130, 0}; // next id, next line
        addRow(list, state, row1, row1Hints, menuStartX, step, columns);
        addRow(list, state, row2, row2Hints, menuStartX, step, columns);
        addRow(list, state, row3, row3Hints, menuStartX, step, columns);

        return list;
    }

    private static void addRow(List<NineDKeySpec> list, int[] state, int[][] keys, String[] hints,
                               float startX, float step, int columns) {
        for (int i = 0; i < keys.length; i++) {
            int line = state[1] + i / columns;
            list.add(k(state[0]++, keys[i][0], hints[i], keys[i][1], Kind.TAP, GROUP_MENU,
                    startX + step * (i % columns), 1 + MENU_LINE_STEP * line, MENU_KEY_SIZE * 100f));
        }
        state[1] += (keys.length + columns - 1) / columns;
    }
}
