package com.dee.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 설정 화면. 조작 설정의 "설정 열기" 키(기본은 지정 안 됨)로 열고, 일시정지 메뉴의 [에디터 설정]으로도 연다.
 * 숫자 칸은 올바른 값을 적는 즉시 적용되고(잘못된 값은 빨갛게 보인다), 화면을 닫을 때 파일에 저장한다.
 * 범위를 벗어나면 가까운 값으로 맞춘다.
 *
 * 구성: [일반] 선택 거리·명령 수 → [기즈모 스냅] 이동/회전/크기 × (Ctrl / Ctrl+Shift) 표 → [옵션] 켜고 끄는 항목 → [관리].
 * 제목과 하단 버튼([기본값]/[완료])은 고정이고, 가운데 내용은 화면(GUI 배율)에 안 들어가면 스크롤된다.
 * 위젯 크기는 GUI 배율과 상관없이 일정하고, 가로가 좁으면 숫자 칸과 글자가 줄어든다.
 */
public class SettingsScreen extends Screen {
    private static final int PANEL_MAX_W = 330;
    private static final int ROW_H = 20;
    private static final int PITCH = 22;
    private static final int HEAD_H = 18;
    private static final int SECTION_GAP = 6;
    private static final int PAD_X = 10;
    private static final int PAD_Y = 6;
    private static final int COL_GAP = 6;
    private static final int TITLE_H = 16;
    private static final int FOOT_H = 20;
    private static final int SCROLL_RESERVE = 10;
    private static final int SCROLL_STEP = 20;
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

    // ---- 스크롤 박스 안의 내용 (contentY 는 박스 내용 맨 위 기준) ----
    private record Entry(AbstractWidget widget, int contentY) {}
    private final List<Entry> entries = new ArrayList<>();
    private final Set<Object> scrollWidgets = Collections.newSetFromMap(new IdentityHashMap<>());
    /** 글자. maxW 보다 길면 …으로 줄인다. */
    private record Label(Component text, int x, int contentY, int color, boolean centered, int maxW) {}
    private final List<Label> labels = new ArrayList<>();
    /** 섹션 구분선 */
    private record Rule(int x1, int x2, int contentY) {}
    private final List<Rule> rules = new ArrayList<>();

    private double scroll;
    private boolean draggingBar;
    private int boxL, boxR, boxTop, boxBottom, contentH, titleY;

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
        entries.clear();
        scrollWidgets.clear();
        labels.clear();
        rules.clear();
        draggingBar = false;

        // ---- 가로: 좁은 화면에서는 판과 숫자 칸이 줄어든다 ----
        int panelW = Math.min(width - 8, PANEL_MAX_W);
        boxL = (width - panelW) / 2;
        boxR = boxL + panelW;
        int cx = boxL + PAD_X;
        int cw = panelW - PAD_X - SCROLL_RESERVE;
        int right = cx + cw;
        int boxW = Math.max(36, Math.min(58, cw / 6));
        int boxRight = right - boxW;               // 오른쪽(기본) 칸의 왼쪽 끝
        int boxLeft = boxRight - COL_GAP - boxW;   // 왼쪽 칸의 왼쪽 끝
        int labelMaxW = boxLeft - cx - 6;          // 표 줄의 이름이 쓸 수 있는 폭
        int labelMaxWide = boxRight - cx - 6;      // 칸이 하나인 줄

        // ---- 내용 (contentY 는 0 부터) ----
        int cy = 0;

        // 일반
        cy = section(cx, right, cy, "dee.settings.section.general");
        cy = numberRow(cx, boxRight, boxW, cy, "reach", "dee.settings.reach", labelMaxWide);
        cy = numberRow(cx, boxRight, boxW, cy, "outbox_per_tick", "dee.settings.outbox_per_tick", labelMaxWide);
        cy += SECTION_GAP;

        // 기즈모 스냅: 이동/회전/크기 × (Ctrl, Ctrl+Shift)
        cy = section(cx, right, cy, "dee.settings.section.snap");
        labels.add(new Label(Component.translatable("dee.settings.col.normal"), boxLeft + boxW / 2, cy, COLOR_SUB, true, boxW + COL_GAP));
        labels.add(new Label(Component.translatable("dee.settings.col.fine"), boxRight + boxW / 2, cy, COLOR_SUB, true, boxW + COL_GAP));
        cy += 12;
        cy = snapRow(cx, boxLeft, boxRight, boxW, cy, "dee.settings.snap_row.move", "snap_move", "snap_move_fine", labelMaxW);
        cy = snapRow(cx, boxLeft, boxRight, boxW, cy, "dee.settings.snap_row.rot", "snap_rot", "snap_rot_fine", labelMaxW);
        cy = snapRow(cx, boxLeft, boxRight, boxW, cy, "dee.settings.snap_row.scale", "snap_scale", "snap_scale_fine", labelMaxW);
        cy += SECTION_GAP;

        // 옵션
        cy = section(cx, right, cy, "dee.settings.section.options");
        cy = addToggle(cx, cw, cy, "translate_input", () -> DeeSettings.translateInput, v -> DeeSettings.translateInput = v);
        cy = addToggle(cx, cw, cy, "export_relative", () -> DeeSettings.exportRelative, v -> DeeSettings.exportRelative = v);
        cy = addToggle(cx, cw, cy, "export_group_tags", () -> DeeSettings.exportGroupTags, v -> DeeSettings.exportGroupTags = v);
        cy = addToggle(cx, cw, cy, "debug", () -> DeeSettings.debug, v -> DeeSettings.debug = v);
        cy += SECTION_GAP;

        // 관리
        cy = section(cx, right, cy, "dee.settings.section.manage");
        addScroll(Button.builder(Component.translatable("dee.settings.cleanup_groups"), b -> {
                    int removed = DisplayGroups.cleanup(GROUP_STALE_DAYS);
                    b.setMessage(Component.translatable("dee.settings.cleanup_groups.done", removed));
                })
                .bounds(cx, 0, cw, ROW_H)
                .tooltip(Tooltip.create(Component.translatable("dee.settings.cleanup_groups.tip", GROUP_STALE_DAYS)))
                .build(), cy);
        cy += PITCH;
        contentH = cy;

        // ---- 세로: 내용이 다 들어가면 딱 맞게, 아니면 남는 높이만큼만 보이고 스크롤 ----
        int maxView = Math.max(48, height - 8 - TITLE_H - 6 - FOOT_H);
        int viewH = Math.min(contentH + 2 * PAD_Y, maxView);
        int totalH = TITLE_H + viewH + 6 + FOOT_H;
        int top0 = Math.max(4, (height - totalH) / 2);
        titleY = top0 + 3;
        boxTop = top0 + TITLE_H;
        boxBottom = boxTop + viewH;
        int footY = boxBottom + 6;

        // 하단: [기본값] 은 작게, [완료] 는 크게 (실수로 기본값을 누르기 어렵게)
        int resetW = (panelW - COL_GAP) * 2 / 5;
        int doneW = panelW - COL_GAP - resetW;
        addRenderableWidget(Button.builder(Component.translatable("dee.settings.reset"), b -> {
                    DeeSettings.resetToDefaults();
                    for (Row r : rows) r.box().setValue(format(field(r.id())));
                    for (Toggle t : toggles) t.button().setMessage(toggleLabel(t.id(), t.get().getAsBoolean()));
                })
                .bounds(boxL, footY, resetW, FOOT_H)
                .tooltip(Tooltip.create(Component.translatable("dee.settings.reset.tip")))
                .build());
        addRenderableWidget(Button.builder(Component.translatable("dee.button.done"), b -> onClose())
                .bounds(boxL + resetW + COL_GAP, footY, doneW, FOOT_H).build());

        scroll = Math.max(0, Math.min(maxScroll(), scroll));
        relayout();
    }

    /** 스크롤 박스에 위젯을 넣는다. 실제 y 는 relayout() 이 정한다. (화면에는 직접 그리고, 클릭은 children 으로 받는다) */
    private <T extends AbstractWidget> T addScroll(T widget, int contentY) {
        entries.add(new Entry(widget, contentY));
        scrollWidgets.add(widget);
        return addWidget(widget);
    }

    /** 섹션 제목과 구분선을 예약하고 다음 줄의 contentY 를 돌려준다. */
    private int section(int x1, int x2, int cy, String key) {
        labels.add(new Label(Component.translatable(key), x1, cy + 3, COLOR_HEADER, false, Integer.MAX_VALUE));
        rules.add(new Rule(x1, x2, cy + HEAD_H - 4));
        return cy + HEAD_H;
    }

    private EditBox addBox(int x, int cy, int boxW, String id) {
        DeeSettings.Field f = field(id);
        EditBox box = new EditBox(font, x, 0, boxW, ROW_H, Component.empty());
        addScroll(box, cy);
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

    private int numberRow(int cx, int boxX, int boxW, int cy, String id, String labelKey, int labelMaxW) {
        addBox(boxX, cy, boxW, id);
        labels.add(new Label(Component.translatable(labelKey), cx, cy + (ROW_H - font.lineHeight) / 2 + 1, COLOR_LABEL, false, labelMaxW));
        return cy + PITCH;
    }

    private int snapRow(int cx, int normalX, int fineX, int boxW, int cy, String labelKey,
                        String normalId, String fineId, int labelMaxW) {
        addBox(normalX, cy, boxW, normalId);
        addBox(fineX, cy, boxW, fineId);
        labels.add(new Label(Component.translatable(labelKey), cx, cy + (ROW_H - font.lineHeight) / 2 + 1, COLOR_LABEL, false, labelMaxW));
        return cy + PITCH;
    }

    private int addToggle(int x, int w, int cy, String id, BooleanSupplier get, Consumer<Boolean> set) {
        Button button = addScroll(Button.builder(toggleLabel(id, get.getAsBoolean()), b -> {
                    set.accept(!get.getAsBoolean());
                    b.setMessage(toggleLabel(id, get.getAsBoolean()));
                })
                .bounds(x, 0, w, ROW_H)
                .tooltip(Tooltip.create(Component.translatable("dee.settings." + id + ".tip")))
                .build(), cy);
        toggles.add(new Toggle(id, button, get));
        return cy + PITCH;
    }

    /** "이름: 켜짐/꺼짐" — 켜진 상태는 초록색으로 보여 한눈에 구분한다. */
    private static Component toggleLabel(String id, boolean on) {
        Component state = Component.translatable(on ? "dee.state.on" : "dee.state.off")
                .withStyle(style -> style.withColor(on ? COLOR_ON : COLOR_SUB));
        return Component.translatable("dee.option.entry", Component.translatable("dee.settings." + id), state);
    }

    // ------------------------------------------------------------------
    // 스크롤
    // ------------------------------------------------------------------

    private int maxScroll() {
        return Math.max(0, contentH + 2 * PAD_Y - (boxBottom - boxTop));
    }

    private int originY() {
        return boxTop + PAD_Y - (int) Math.round(scroll);
    }

    /** 스크롤 위치에 맞춰 위젯 y 를 옮기고, 박스 밖으로 완전히 나간 위젯은 숨긴다(클릭도 막힘). */
    private void relayout() {
        int origin = originY();
        for (Entry e : entries) {
            AbstractWidget w = e.widget();
            int y = origin + e.contentY();
            w.setY(y);
            boolean visible = y + w.getHeight() > boxTop && y < boxBottom;
            w.setVisible(visible); // 26.4: visible 필드가 protected 로 바뀜
            w.active = visible;
        }
    }

    private void scrollTo(double value) {
        scroll = Math.max(0, Math.min(maxScroll(), value));
        relayout();
    }

    private boolean inBox(double x, double y) {
        return x >= boxL && x < boxR && y >= boxTop && y < boxBottom;
    }

    private int thumbHeight() {
        int boxH = boxBottom - boxTop;
        return Math.max(16, boxH * boxH / (contentH + 2 * PAD_Y));
    }

    private void dragBarTo(double mouseY) {
        int boxH = boxBottom - boxTop;
        int thumbH = thumbHeight();
        double ratio = (mouseY - boxTop - thumbH / 2.0) / Math.max(1, boxH - thumbH);
        scrollTo(ratio * maxScroll());
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (inBox(mouseX, mouseY) && maxScroll() > 0) {
            scrollTo(scroll - verticalAmount * SCROLL_STEP);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        boolean left = event.button() == InputConstants.MOUSE_BUTTON_LEFT;
        // 스크롤바 잡기
        if (left && maxScroll() > 0 && inBox(mouseX, mouseY) && mouseX >= boxR - SCROLL_RESERVE + 1) {
            draggingBar = true;
            dragBarTo(mouseY);
            return true;
        }
        // 박스 밖 클릭은 (일부만 보이는) 스크롤 위젯으로 넘기지 않는다
        if (!inBox(mouseX, mouseY)) {
            for (GuiEventListener child : children()) {
                if (!scrollWidgets.contains(child) && child.mouseClicked(event, doubleClick)) {
                    setFocused(child);
                    if (left) setDragging(true);
                    return true;
                }
            }
            setFocused(null);
            return false;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingBar) {
            dragBarTo(event.y());
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        draggingBar = false;
        return super.mouseReleased(event);
    }

    // ------------------------------------------------------------------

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

    /** maxW 보다 길면 …으로 줄인 글자. */
    private String fit(Component text, int maxW) {
        String s = text.getString();
        if (maxW == Integer.MAX_VALUE || font.width(s) <= maxW) return s;
        int ellipsis = font.width("…");
        return font.plainSubstrByWidth(s, Math.max(0, maxW - ellipsis)) + "…";
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        // 26.4: 마우스 좌표/partial tick 인자가 사라지고 GuiGraphicsExtractor 가 직접 들고 있다.
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        // 바탕 판 (위젯보다 먼저 그린다)
        graphics.fill(boxL - 1, boxTop - 1, boxR + 1, boxBottom + 1, 0xFF000000);
        graphics.fill(boxL, boxTop, boxR, boxBottom, 0xC0101010);
        // 고정 위젯(하단 버튼)과 배경
        super.extractRenderState(graphics);
        graphics.centeredText(font, title, width / 2, titleY, 0xFFFFFFFF);

        // 스크롤 박스: 박스 밖에서는 호버 효과가 생기지 않도록 마우스를 감춘다.
        // (26.4: 위젯이 마우스 좌표를 GuiGraphicsExtractor 에서 읽으므로 extractWithoutMouse 를 쓴다)
        boolean hover = inBox(mouseX, mouseY);
        Runnable drawScrollWidgets = () -> {
            for (Entry e : entries) {
                if (e.widget().isVisible()) e.widget().extractRenderState(graphics);
            }
        };

        graphics.enableScissor(boxL, boxTop, boxR, boxBottom);
        if (hover) {
            drawScrollWidgets.run();
        } else {
            graphics.extractWithoutMouse(drawScrollWidgets);
        }
        int origin = originY();
        for (Rule r : rules) {
            int y = origin + r.contentY();
            if (y + 1 > boxTop && y < boxBottom) graphics.fill(r.x1(), y, r.x2(), y + 1, 0x60FFFFFF);
        }
        for (Label l : labels) {
            int y = origin + l.contentY();
            if (y + font.lineHeight <= boxTop || y >= boxBottom) continue;
            String s = fit(l.text(), l.maxW());
            if (l.centered()) graphics.centeredText(font, Component.literal(s).withStyle(l.text().getStyle()), l.x(), y, l.color());
            else graphics.text(font, Component.literal(s).withStyle(l.text().getStyle()), l.x(), y, l.color());
        }
        graphics.disableScissor();

        drawScrollbar(graphics);
    }

    private void drawScrollbar(GuiGraphicsExtractor graphics) {
        int max = maxScroll();
        if (max <= 0) return;
        int boxH = boxBottom - boxTop;
        int x1 = boxR - 6;
        int x2 = boxR - 2;
        int thumbH = thumbHeight();
        int thumbY = boxTop + (int) Math.round((boxH - thumbH) * (scroll / max));
        graphics.fill(x1, boxTop + 1, x2, boxBottom - 1, 0x40FFFFFF);
        graphics.fill(x1, thumbY, x2, thumbY + thumbH, draggingBar ? 0xFFFFFFFF : 0xFFA0A0A0);
    }
}