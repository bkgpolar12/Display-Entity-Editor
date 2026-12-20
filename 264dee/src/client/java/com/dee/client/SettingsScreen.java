package com.dee.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 설정 화면. 조작 설정의 "설정 열기" 키(기본은 지정 안 됨)로 열고, 일시정지 메뉴의 [에디터 설정]으로도 연다.
 * 숫자 칸은 올바른 값을 적는 즉시 적용되고(잘못된 값은 빨갛게 보인다), 화면을 닫을 때 파일에 저장한다.
 * 범위를 벗어나면 가까운 값으로 맞춘다.
 *
 * 구성: [일반] 선택 거리·명령 수 → [기즈모 스냅] 이동/회전/크기 × (Ctrl / Ctrl+Shift) 표 → [옵션] 켜고 끄는 항목 → [관리] → 하단 버튼.
 */
public class SettingsScreen extends Screen {
    private static final int PANEL_MAX_W = 330;
    private static final int PAD = 12;
    private static final int BOX_W = 58;
    private static final int COL_GAP = 6;
    private static final int SECTION_GAP = 6;
    /** 이 일수 동안 에디터에서 보지 못한 그룹을 정리 대상으로 본다. */
    private static final int GROUP_STALE_DAYS = 90;

    private static final int COLOR_LABEL = 0xFFE0E0E0;
    private static final int COLOR_HEADER = 0xFFFFD866;
    private static final int COLOR_SUB = 0xFFA0A0A0;
    private static final int COLOR_BAD = 0xFFFF5555;
    private static final int COLOR_ON = 0xFF7CFC7C;

    private record Row(String id, EditBox box) {}
    private final List<Row> rows = new ArrayList<>();
    /** 켜고 끄는 항목. 기본값 복원 때 글자를 다시 맞추려고 들고 있는다. */
    private record Toggle(String id, Button button, BooleanSupplier get) {}
    private final List<Toggle> toggles = new ArrayList<>();

    /** 그려야 하는 글자(섹션 제목, 칸 이름 등). init 에서 위치까지 정해 둔다. */
    private record Text(Component text, int x, int y, int color, boolean centered) {}
    private final List<Text> texts = new ArrayList<>();
    /** 섹션 구분선: {x1, y, x2} */
    private final List<int[]> lines = new ArrayList<>();

    private int panelX, panelY, panelW, panelH;
    private int unit;

    /** 닫으면 돌아갈 화면. 일시정지 메뉴에서 열었으면 그 메뉴로 돌아간다. 없으면 게임 화면. */
    private final Screen parent;

    public SettingsScreen() {
        this(null);
    }

    public SettingsScreen(Screen parent) {
        super(Component.translatable("dee.settings.title"));
        this.parent = parent;
    }

    private static String format(DeeSettings.Field f) {
        double v = DeeSettings.get(f.id());
        return f.integer() ? String.valueOf((long) v) : String.format(Locale.ROOT, "%s", v);
    }

    private static DeeSettings.Field field(String id) {
        for (DeeSettings.Field f : DeeSettings.FIELDS) if (f.id().equals(id)) return f;
        throw new IllegalArgumentException(id);
    }

    @Override
    protected void init() {
        rows.clear();
        toggles.clear();
        texts.clear();
        lines.clear();

        // ---- 세로 배치 계산: 줄 높이(unit)를 화면 높이에 맞춘다 ----
        // 제목 1.6 + 섹션 제목 4개(각 1.0) + 표 머리 0.9 + 숫자 줄 5 + 토글 4 + 관리 1 + 하단 1.3 + 섹션 사이 틈
        double weight = 1.6 + 4 * 1.0 + 0.9 + 5 + 4 + 1 + 1.3;
        unit = (int) Math.max(15, Math.min(22, (height - 12 - 3 * SECTION_GAP) / weight));
        int h = Math.min(20, unit - 2); // 위젯 높이

        panelW = Math.min(width - 16, PANEL_MAX_W);
        panelX = (width - panelW) / 2;
        int cx = panelX + PAD;
        int cw = panelW - PAD * 2;
        int right = cx + cw;
        int boxRight = right - BOX_W;               // 오른쪽(기본) 칸의 왼쪽 끝
        int boxLeft = boxRight - COL_GAP - BOX_W;   // 왼쪽 칸의 왼쪽 끝

        int y = Math.max(4, (height - (int) (weight * unit) - 3 * SECTION_GAP) / 2);
        panelY = y - 6;

        // 제목
        texts.add(new Text(title, width / 2, y + 2, 0xFFFFFFFF, true));
        y += (int) (unit * 1.6);

        // ---- 일반 ----
        y = section(cx, right, y, "dee.settings.section.general");
        y = numberRow(cx, boxRight, y, h, "reach", "dee.settings.reach");
        y = numberRow(cx, boxRight, y, h, "outbox_per_tick", "dee.settings.outbox_per_tick");
        y += SECTION_GAP;

        // ---- 기즈모 스냅: 이동/회전/크기 × (Ctrl, Ctrl+Shift) ----
        y = section(cx, right, y, "dee.settings.section.snap");
        texts.add(new Text(Component.translatable("dee.settings.col.normal"), boxLeft + BOX_W / 2, y + 1, COLOR_SUB, true));
        texts.add(new Text(Component.translatable("dee.settings.col.fine"), boxRight + BOX_W / 2, y + 1, COLOR_SUB, true));
        y += (int) (unit * 0.9);
        y = snapRow(cx, boxLeft, boxRight, y, h, "dee.settings.snap_row.move", "snap_move", "snap_move_fine");
        y = snapRow(cx, boxLeft, boxRight, y, h, "dee.settings.snap_row.rot", "snap_rot", "snap_rot_fine");
        y = snapRow(cx, boxLeft, boxRight, y, h, "dee.settings.snap_row.scale", "snap_scale", "snap_scale_fine");
        y += SECTION_GAP;

        // ---- 옵션 ----
        y = section(cx, right, y, "dee.settings.section.options");
        y = addToggle(cx, cw, y, h, "translate_input", () -> DeeSettings.translateInput, v -> DeeSettings.translateInput = v);
        y = addToggle(cx, cw, y, h, "export_relative", () -> DeeSettings.exportRelative, v -> DeeSettings.exportRelative = v);
        y = addToggle(cx, cw, y, h, "export_group_tags", () -> DeeSettings.exportGroupTags, v -> DeeSettings.exportGroupTags = v);
        y = addToggle(cx, cw, y, h, "debug", () -> DeeSettings.debug, v -> DeeSettings.debug = v);
        y += SECTION_GAP;

        // ---- 관리 ----
        y = section(cx, right, y, "dee.settings.section.manage");
        addRenderableWidget(Button.builder(Component.translatable("dee.settings.cleanup_groups"), b -> {
                    int removed = DisplayGroups.cleanup(GROUP_STALE_DAYS);
                    b.setMessage(Component.translatable("dee.settings.cleanup_groups.done", removed));
                })
                .bounds(cx, y, cw, h)
                .tooltip(Tooltip.create(Component.translatable("dee.settings.cleanup_groups.tip", GROUP_STALE_DAYS)))
                .build());
        y += unit + SECTION_GAP;

        // ---- 하단: [기본값] 은 작게, [완료] 는 크게 (실수로 기본값을 누르기 어렵게) ----
        int resetW = (cw - COL_GAP) * 2 / 5;
        int doneW = cw - COL_GAP - resetW;
        int footH = Math.min(20, unit);
        addRenderableWidget(Button.builder(Component.translatable("dee.settings.reset"), b -> {
                    DeeSettings.resetToDefaults();
                    for (Row r : rows) r.box().setValue(format(field(r.id())));
                    for (Toggle t : toggles) t.button().setMessage(toggleLabel(t.id(), t.get().getAsBoolean()));
                })
                .bounds(cx, y, resetW, footH)
                .tooltip(Tooltip.create(Component.translatable("dee.settings.reset.tip")))
                .build());
        addRenderableWidget(Button.builder(Component.translatable("dee.button.done"), b -> onClose())
                .bounds(cx + resetW + COL_GAP, y, doneW, footH).build());
        y += footH;

        panelH = y + 8 - panelY;
    }

    /** 섹션 제목과 구분선을 예약하고 다음 줄의 y 를 돌려준다. */
    private int section(int x1, int x2, int y, String key) {
        texts.add(new Text(Component.translatable(key), x1, y + 1, COLOR_HEADER, false));
        lines.add(new int[]{x1, y + unit - 5, x2});
        return y + unit;
    }

    private EditBox addBox(int x, int y, int h, String id) {
        DeeSettings.Field f = field(id);
        EditBox box = addRenderableWidget(new EditBox(font, x, y, BOX_W, h, Component.empty()));
        box.setMaxLength(8);
        box.setValue(format(f));
        box.setTooltip(Tooltip.create(Component.translatable("dee.settings." + id)
                .append(Component.literal(String.format(Locale.ROOT, "  (%s~%s)",
                        f.integer() ? String.valueOf((long) f.min()) : String.valueOf(f.min()),
                        f.integer() ? String.valueOf((long) f.max()) : String.valueOf(f.max()))))));
        box.setResponder(s -> {
            try {
                DeeSettings.set(id, Double.parseDouble(s.trim()));
                box.setTextColor(COLOR_LABEL);
            } catch (NumberFormatException ignored) {
                // 입력 중이라 아직 숫자가 아니면 마지막 올바른 값을 그대로 두고, 칸만 빨갛게 보여 준다
                box.setTextColor(COLOR_BAD);
            }
        });
        rows.add(new Row(id, box));
        return box;
    }

    private int numberRow(int cx, int boxX, int y, int h, String id, String labelKey) {
        addBox(boxX, y, h, id);
        texts.add(new Text(Component.translatable(labelKey), cx, y + (h - font.lineHeight) / 2 + 1, COLOR_LABEL, false));
        return y + unit;
    }

    private int snapRow(int cx, int normalX, int fineX, int y, int h, String labelKey, String normalId, String fineId) {
        addBox(normalX, y, h, normalId);
        addBox(fineX, y, h, fineId);
        texts.add(new Text(Component.translatable(labelKey), cx, y + (h - font.lineHeight) / 2 + 1, COLOR_LABEL, false));
        return y + unit;
    }

    private int addToggle(int x, int w, int y, int h, String id, BooleanSupplier get, Consumer<Boolean> set) {
        Button button = addRenderableWidget(Button.builder(toggleLabel(id, get.getAsBoolean()), b -> {
                    set.accept(!get.getAsBoolean());
                    b.setMessage(toggleLabel(id, get.getAsBoolean()));
                })
                .bounds(x, y, w, h)
                .tooltip(Tooltip.create(Component.translatable("dee.settings." + id + ".tip")))
                .build());
        toggles.add(new Toggle(id, button, get));
        return y + unit;
    }

    /** "이름: 켜짐/꺼짐" — 켜진 상태는 초록색으로 보여 한눈에 구분한다. */
    private static Component toggleLabel(String id, boolean on) {
        Component state = Component.translatable(on ? "dee.state.on" : "dee.state.off")
                .withStyle(style -> style.withColor(on ? COLOR_ON : COLOR_SUB));
        return Component.translatable("dee.option.entry", Component.translatable("dee.settings." + id), state);
    }

    @Override
    public void onClose() {
        // 칸에 남은 값도 범위 안으로 맞춰 저장한다
        for (Row r : rows) {
            try {
                DeeSettings.set(r.id(), Double.parseDouble(r.box().getValue().trim()));
            } catch (NumberFormatException ignored) {
                // 숫자가 아니면 마지막 올바른 값 유지
            }
        }
        DeeSettings.save();
        minecraft.gui.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        // 일시정지 메뉴에서 열었으면 싱글플레이의 일시정지를 그대로 유지한다. (false 면 이 화면을 여는 순간 게임이 다시 돈다)
        return parent != null && parent.isPauseScreen();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        // 26.4: 마우스 좌표/partial tick 인자가 사라지고 GuiGraphicsExtractor 가 직접 들고 있다.
        // 바탕 판 (위젯보다 먼저 그린다)
        graphics.fill(panelX - 1, panelY - 1, panelX + panelW + 1, panelY + panelH + 1, 0xFF000000);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xC0101010);
        super.extractRenderState(graphics);
        for (int[] l : lines) graphics.fill(l[0], l[1], l[2], l[1] + 1, 0x60FFFFFF);
        for (Text t : texts) {
            if (t.centered()) graphics.centeredText(font, t.text(), t.x(), t.y(), t.color());
            else graphics.text(font, t.text(), t.x(), t.y(), t.color());
        }
    }
}
