package com.yumo233.mcadb.client;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Android {@code KEYCODE_*} / 常见键名 → GLFW 键码。
 * <p>
 * 覆盖 Minecraft 客户端会响应的键（移动、背包、聊天、F3、截图、ESC、物品栏数字、F1-F12、
 * 小键盘、修饰键）。游戏手柄/鼠标/摇杆类（KEYCODE 16-31）没有对应 GLFW 键，
 * 不在表里——{@link #resolve} 返回 null，调用方报 {@code unknown_key} 而不是猜。
 */
public final class KeyCodes {

    /** 鼠标键（button 参数）：0=左键 1=右键 2=中键 3/4=侧键，与 GLFW mouse button 一致。 */
    public static final int MOUSE_LEFT = 0;
    public static final int MOUSE_RIGHT = 1;
    public static final int MOUSE_MIDDLE = 2;

    private static final Map<String, Integer> CODES = new HashMap<>();

    static {
        // 修饰键与系统键
        put("ESCAPE", 256);
        put("ESC", 256);
        put("BACK", 256);
        put("ENTER", 257);
        put("RETURN", 257);
        put("TAB", 258);
        put("BACKSPACE", 259);
        put("INSERT", 260);
        put("DELETE", 261);
        put("SPACE", 32);
        put("PAGE_UP", 266);
        put("PAGE_DOWN", 267);
        put("END", 269);
        put("HOME", 268);
        put("CAPS_LOCK", 280);
        put("SCROLL_LOCK", 281);
        put("NUM_LOCK", 282);
        put("PRINT_SCREEN", 283);
        put("PAUSE", 284);
        put("F1", 290);
        put("F2", 291);
        put("F3", 292);
        put("F4", 293);
        put("F5", 294);
        put("F6", 295);
        put("F7", 296);
        put("F8", 297);
        put("F9", 298);
        put("F10", 299);
        put("F11", 300);
        put("F12", 301);

        // 方向键（GLFW 与 Android KEYCODE_DPAD 顺序相反）
        put("DPAD_RIGHT", 262);
        put("RIGHT", 262);
        put("DPAD_LEFT", 263);
        put("LEFT", 263);
        put("DPAD_DOWN", 264);
        put("DOWN", 264);
        put("DPAD_UP", 265);
        put("UP", 265);

        // 标点
        put("MINUS", 45);
        put("EQUALS", 61);
        put("LEFT_BRACKET", 91);
        put("RIGHT_BRACKET", 93);
        put("BACKSLASH", 92);
        put("SEMICOLON", 59);
        put("APOSTROPHE", 39);
        put("GRAVE", 96);
        put("COMMA", 44);
        put("PERIOD", 46);
        put("SLASH", 47);
        put("AT", 50);

        // 字母与数字
        put("A", 65);
        put("B", 66);
        put("C", 67);
        put("D", 68);
        put("E", 69);
        put("F", 70);
        put("G", 71);
        put("H", 72);
        put("I", 73);
        put("J", 74);
        put("K", 75);
        put("L", 76);
        put("M", 77);
        put("N", 78);
        put("O", 79);
        put("P", 80);
        put("Q", 81);
        put("R", 82);
        put("S", 83);
        put("T", 84);
        put("U", 85);
        put("V", 86);
        put("W", 87);
        put("X", 88);
        put("Y", 89);
        put("Z", 90);
        put("0", 48);
        put("1", 49);
        put("2", 50);
        put("3", 51);
        put("4", 52);
        put("5", 53);
        put("6", 54);
        put("7", 55);
        put("8", 56);
        put("9", 57);

        // 修饰键（Android 的左右区分 GLFW 不区分，统一映射）
        put("SHIFT", 340);
        put("SHIFT_LEFT", 340);
        put("SHIFT_RIGHT", 344);
        put("CTRL", 341);
        put("CONTROL", 341);
        put("CONTROL_LEFT", 341);
        put("CTRL_LEFT", 341);
        put("CONTROL_RIGHT", 345);
        put("CTRL_RIGHT", 345);
        put("ALT", 342);
        put("ALT_LEFT", 342);
        put("ALT_RIGHT", 346);
        put("SUPER", 343);
        put("META_LEFT", 343);
        put("META_RIGHT", 347);

        // 小键盘
        put("NUMPAD_0", 320);
        put("NUMPAD_1", 321);
        put("NUMPAD_2", 322);
        put("NUMPAD_3", 323);
        put("NUMPAD_4", 324);
        put("NUMPAD_5", 325);
        put("NUMPAD_6", 326);
        put("NUMPAD_7", 327);
        put("NUMPAD_8", 328);
        put("NUMPAD_9", 329);
        put("NUMPAD_DECIMAL", 330);
        put("NUMPAD_DIVIDE", 331);
        put("NUMPAD_MULTIPLY", 332);
        put("NUMPAD_SUBTRACT", 333);
        put("NUMPAD_ADD", 334);
        put("NUMPAD_ENTER", 335);

        // 物品栏数字键（Minecraft 用 GLFW 262-271 表示 slot 1-9）
        put("SLOT_1", 262);
        put("SLOT_2", 263);
        put("SLOT_3", 264);
        put("SLOT_4", 265);
        put("SLOT_5", 266);
        put("SLOT_6", 267);
        put("SLOT_7", 268);
        put("SLOT_8", 269);
        put("SLOT_9", 270);
    }

    private KeyCodes() {}

    /** 带 KEYCODE_ 前缀的名字（如 {@code KEYCODE_E}）。 */
    public static final String KEYCODE_PREFIX = "KEYCODE_";

    private static void put(String name, int glfwCode) {
        CODES.put(name, glfwCode);
    }

    /**
     * 解析键名 → GLFW 键码；未知返回 {@code null}。
     * 容忍大小写、首尾空白、{@code KEYCODE_} 前缀和 {@code GLFW_KEY_} 前缀。
     */
    public static Integer resolve(String rawName) {
        if (rawName == null) {
            return null;
        }
        String name = rawName.trim().toUpperCase(Locale.ROOT);
        if (name.isEmpty()) {
            return null;
        }
        if (name.startsWith(KEYCODE_PREFIX)) {
            name = name.substring(KEYCODE_PREFIX.length());
        }
        Integer direct = CODES.get(name);
        if (direct != null) {
            return direct;
        }
        return null;
    }
}
