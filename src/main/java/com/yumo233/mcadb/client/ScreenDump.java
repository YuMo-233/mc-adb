package com.yumo233.mcadb.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code GET /api/screen/ui} 的控件树导出（对应 adb 的 uiautomator dump）。
 * <p>
 * 坐标全部是 **GUI 缩放后的屏幕坐标**，左上角原点。不可见控件不返回，{@code active=false} 的保留。
 * id 规则：能拿到文本用「类名小写.文本」，否则「类名小写.序号」。**不保证跨版本稳定**，
 * AI 应优先按 {@code text + type} 匹配。
 */
public final class ScreenDump {

    private static final int MAX_DEPTH = 8;
    private static final int MAX_WIDGETS = 600;

    private ScreenDump() {
    }

    /** 整个当前界面 dump；没有界面时返回 {@code {"screen":null}}。 */
    public static Map<String, Object> dump() {
        Minecraft minecraft = Minecraft.getInstance();
        Map<String, Object> out = new LinkedHashMap<>();
        Screen screen = minecraft.screen;
        if (screen == null) {
            out.put("screen", null);
            out.put("width", minecraft.getWindow().getGuiScaledWidth());
            out.put("height", minecraft.getWindow().getGuiScaledHeight());
            out.put("widgets", List.of());
            return out;
        }
        Context context = new Context(screen.getFocused());
        context.result.put("screen", screen.getClass().getName());
        context.result.put("width", minecraft.getWindow().getGuiScaledWidth());
        context.result.put("height", minecraft.getWindow().getGuiScaledHeight());
        walk(screen, context, 0);
        context.result.put("widgets", context.widgets);
        if (context.widgets.size() >= MAX_WIDGETS) {
            context.result.put("truncated", true);
        }
        if (!context.slots.isEmpty()) {
            context.result.put("slots", context.slots);
        }
        return context.result;
    }

    private static final class Context {
        final Map<String, Object> result = new LinkedHashMap<>();
        final List<Map<String, Object>> widgets = new ArrayList<>();
        final List<Map<String, Object>> slots = new ArrayList<>();
        final Map<String, Integer> perTypeCounter = new HashMap<>();
        final GuiEventListener focused;

        Context(GuiEventListener focused) {
            this.focused = focused;
        }
    }

    private static void walk(Object node, Context context, int depth) {
        if (node == null || depth > MAX_DEPTH || context.widgets.size() >= MAX_WIDGETS) {
            return;
        }
        if (node instanceof AbstractContainerScreen<?> containerScreen) {
            collectSlots(containerScreen, context);
        }
        if (node instanceof AbstractWidget widget) {
            if (!widget.visible) {
                return;
            }
            context.widgets.add(widgetToMap(widget, context));
        }
        // Screen / AbstractContainerEventHandler 不是 Iterable，控件树挂在 children() 上；
        // 早先只认 Iterable，导致标题界面 dump 出空的 widgets 列表。
        for (Object child : childrenOf(node)) {
            walk(child, context, depth + 1);
        }
    }

    private static List<?> childrenOf(Object node) {
        if (node instanceof ContainerEventHandler handler) {
            List<? extends GuiEventListener> children = handler.children();
            if (children != null && !children.isEmpty()) {
                return children;
            }
        }
        if (node instanceof Iterable<?> iterable) {
            List<Object> copy = new ArrayList<>();
            for (Object item : iterable) {
                copy.add(item);
            }
            return copy;
        }
        return List.of();
    }

    private static void collectSlots(AbstractContainerScreen<?> screen, Context context) {
        int left = screen.getGuiLeft();
        int top = screen.getGuiTop();
        for (Slot slot : screen.getMenu().slots) {
            if (!slot.isActive()) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("type", "Slot");
            entry.put("id", "slot." + slot.index);
            entry.put("x", left + slot.x);
            entry.put("y", top + slot.y);
            entry.put("w", 18);
            entry.put("h", 18);
            entry.put("active", true);
            entry.put("hover", screen.getSlotUnderMouse() == slot);
            if (slot.hasItem()) {
                entry.put("item", slot.getItem().getHoverName().getString());
                entry.put("count", slot.getItem().getCount());
            }
            // Slot 也进统一的 widgets 列表（G13 要求能按 type=Slot 找到），
            // 另外单独留一份 slots 方便按槽位顺序取。
            if (context.widgets.size() < MAX_WIDGETS) {
                context.widgets.add(entry);
            }
            context.slots.add(entry);
        }
    }

    private static Map<String, Object> widgetToMap(AbstractWidget widget, Context context) {
        String type = simpleName(widget);
        String text = widget.getMessage() == null ? "" : widget.getMessage().getString();
        if (widget instanceof EditBox editBox) {
            text = editBox.getValue();
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("type", type);
        entry.put("id", idFor(type, text, context));
        entry.put("text", text);
        entry.put("x", widget.getX());
        entry.put("y", widget.getY());
        entry.put("w", widget.getWidth());
        entry.put("h", widget.getHeight());
        entry.put("active", widget.active);
        entry.put("hover", widget.isHovered());
        if (widget == context.focused) {
            entry.put("focused", true);
        }
        return entry;
    }

    private static String simpleName(Object object) {
        String simple = object.getClass().getSimpleName();
        return simple.isEmpty() ? object.getClass().getName() : simple;
    }

    private static String idFor(String type, String text, Context context) {
        String normalizedText = text.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "_");
        if (!normalizedText.isEmpty() && normalizedText.length() <= 40) {
            return type.toLowerCase(Locale.ROOT) + "." + normalizedText;
        }
        int index = context.perTypeCounter.merge(type, 1, Integer::sum) - 1;
        return type.toLowerCase(Locale.ROOT) + "." + index;
    }
}
