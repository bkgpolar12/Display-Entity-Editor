package com.dee.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 복제 도구 화면: 선형 배열 / 원형 배열 / 대칭. 기준점은 선택의 피벗(사용자 피벗이 있으면 그것)이다.
 * 만들기를 누르면 원본은 두고 복사본만 만들어 선택한다. 되돌리기 한 번으로 모두 지워진다.
 */
public class ArrayToolScreen extends Screen {
    private static final int W = 220;
    private static final int ROW_H = 20;
    private static final int PITCH = 24;

    // 값은 화면을 다시 열어도 마지막 값이 남는다
    private static EditorOps.ArrayKind kind = EditorOps.ArrayKind.LINEAR;
    private static int count = 4;
    private static double dx = 1.0, dy = 0.0, dz = 0.0;
    private static int axis = 1;
    private static double angle = 360.0;
    private static boolean rotateCopies = true;

    public ArrayToolScreen() {
        super(Component.translatable("dee.array.title"));
    }

    private static final String[] AXIS_NAMES = {"X", "Y", "Z"};

    @Override
    protected void init() {
        int left = (width - W) / 2;
        int y = 40;

        addRenderableWidget(Button.builder(
                        Component.translatable("dee.option.entry", Component.translatable("dee.array.mode"),
                                Component.translatable("dee.array.kind." + kind.name().toLowerCase(Locale.ROOT))),
                        b -> {
                            kind = EditorOps.ArrayKind.values()[(kind.ordinal() + 1) % EditorOps.ArrayKind.values().length];
                            rebuildWidgets();
                        })
                .bounds(left, y, W, ROW_H).build());
        y += PITCH;

        if (kind != EditorOps.ArrayKind.MIRROR) {
            y = intRow(left, y, "dee.array.count", count, 2, 64, v -> count = v);
        }
        switch (kind) {
            case LINEAR -> {
                y = numRow(left, y, "dee.array.offset_x", dx, v -> dx = v);
                y = numRow(left, y, "dee.array.offset_y", dy, v -> dy = v);
                y = numRow(left, y, "dee.array.offset_z", dz, v -> dz = v);
            }
            case CIRCULAR -> {
                y = axisButton(left, y);
                y = numRow(left, y, "dee.array.angle", angle, v -> angle = v);
                y = toggle(left, y, "dee.array.rotate_copies", rotateCopies, v -> rotateCopies = v);
            }
            case MIRROR -> y = axisButton(left, y);
        }

        y += 6;
        int half = (W - 4) / 2;
        addRenderableWidget(Button.builder(Component.translatable("dee.array.apply"), b -> apply())
                .bounds(left, y, half, ROW_H).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> onClose())
                .bounds(left + W - half, y, half, ROW_H).build());
    }

    private int axisButton(int left, int y) {
        addRenderableWidget(Button.builder(
                        Component.translatable("dee.option.entry", Component.translatable("dee.array.axis"), AXIS_NAMES[axis]),
                        b -> {
                            axis = (axis + 1) % 3;
                            b.setMessage(Component.translatable("dee.option.entry", Component.translatable("dee.array.axis"), AXIS_NAMES[axis]));
                        })
                .bounds(left, y, W, ROW_H)
                .tooltip(Tooltip.create(Component.translatable("dee.array.axis.tip")))
                .build());
        return y + PITCH;
    }

    private int toggle(int left, int y, String key, boolean value, Consumer<Boolean> set) {
        boolean[] box = {value};
        addRenderableWidget(Button.builder(toggleLabel(key, value), b -> {
                    box[0] = !box[0];
                    set.accept(box[0]);
                    b.setMessage(toggleLabel(key, box[0]));
                })
                .bounds(left, y, W, ROW_H)
                .tooltip(Tooltip.create(Component.translatable(key + ".tip")))
                .build());
        return y + PITCH;
    }

    private static Component toggleLabel(String key, boolean on) {
        return Component.translatable("dee.option.entry", Component.translatable(key),
                Component.translatable(on ? "dee.state.on" : "dee.state.off"));
    }

    private int intRow(int left, int y, String key, int value, int min, int max, Consumer<Integer> set) {
        EditBox f = addRenderableWidget(new EditBox(font, left + 110, y, W - 110, ROW_H, Component.empty()));
        f.setValue(String.valueOf(value));
        f.setTooltip(Tooltip.create(Component.translatable(key + ".tip", min, max)));
        Predicate<String> ok = s -> s.matches("\\d{0,3}");
        f.setResponder(s -> {
            if (!ok.test(s) || s.isEmpty()) return;
            set.accept(Math.max(min, Math.min(max, Integer.parseInt(s))));
        });
        return y + PITCH;
    }

    private int numRow(int left, int y, String key, double value, Consumer<Double> set) {
        EditBox f = addRenderableWidget(new EditBox(font, left + 110, y, W - 110, ROW_H, Component.empty()));
        f.setMaxLength(10);
        f.setValue(String.format(Locale.ROOT, "%s", value));
        f.setResponder(s -> {
            try {
                set.accept(Double.parseDouble(s.trim()));
            } catch (NumberFormatException ignored) {
                // 입력 중이라 아직 숫자가 아니면 마지막 올바른 값을 그대로 둔다
            }
        });
        return y + PITCH;
    }

    private void apply() {
        onClose();
        EditorOps.arrayTool(minecraft, kind, count, new Vec3(dx, dy, dz), axis, angle, rotateCopies);
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(null);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        // 26.4: 마우스 좌표/partial tick 인자가 사라지고 GuiGraphicsExtractor 가 직접 들고 있다.
        super.extractRenderState(graphics);
        graphics.centeredText(font, title, width / 2, 14, 0xFFFFFFFF);
        graphics.centeredText(font, Component.translatable("dee.array.hint"), width / 2, 26, 0xFFA0A0A0);
        int left = (width - W) / 2;
        int y = 40 + PITCH;
        if (kind != EditorOps.ArrayKind.MIRROR) {
            graphics.text(font, Component.translatable("dee.array.count"), left, y + 6, 0xFFE0E0E0, false);
            y += PITCH;
        }
        switch (kind) {
            case LINEAR -> {
                for (String k : new String[]{"dee.array.offset_x", "dee.array.offset_y", "dee.array.offset_z"}) {
                    graphics.text(font, Component.translatable(k), left, y + 6, 0xFFE0E0E0, false);
                    y += PITCH;
                }
            }
            case CIRCULAR -> graphics.text(font, Component.translatable("dee.array.angle"), left, y + PITCH + 6, 0xFFE0E0E0, false);
            case MIRROR -> { }
        }
    }
}
