package com.dee.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Ctrl+S 로 여는 "템플릿 이름 입력" 창. 선택한 것을 바로 저장하지 않고, 이름을 적어야 저장한다.
 * 같은 이름의 템플릿이 이미 있으면 한 번 더 눌러야 덮어쓴다. Enter 로 저장, ESC 로 취소.
 */
public class TemplateNameScreen extends Screen {
    private static final int ROW_H = 20;
    private static final int COLOR_ERR = 0xFFFF5555;
    private static final int COLOR_WARN = 0xFFFFAA00;

    private static final int ENTER = InputConstants.KEY_RETURN;
    private static final int ENTER_PAD = InputConstants.KEY_NUMPADENTER;

    private EditBox nameBox;
    private int boxX;
    private int boxY;
    private int boxW;

    /** 덮어쓰기 확인을 기다리는 이름. 이름을 고치면 풀린다. */
    private String armedOverwrite;
    private Component status = Component.empty();
    private int statusColor = COLOR_ERR;
    /** 창이 열릴 때 이미 눌려 있던 Enter 가 바로 저장으로 이어지지 않게, 한 번 뗄 때까지는 처리하지 않는다. */
    private boolean enterHeld = true;

    public TemplateNameScreen() {
        super(Component.translatable("dee.name.title"));
    }

    @Override
    protected void init() {
        boxW = Math.min(width - 20, 260);
        boxX = (width - boxW) / 2;
        boxY = height / 2 - ROW_H / 2;

        nameBox = addRenderableWidget(new EditBox(font, boxX, boxY, boxW, ROW_H, Component.empty()));
        nameBox.setMaxLength(60);
        nameBox.setHint(Component.translatable("dee.name.hint"));
        nameBox.setResponder(s -> {
            armedOverwrite = null;
            status = Component.empty();
        });
        setInitialFocus(nameBox);

        int half = (boxW - 4) / 2;
        int buttonY = boxY + ROW_H + 8;
        addRenderableWidget(Button.builder(Component.translatable("dee.name.save"), b -> save())
                .bounds(boxX, buttonY, half, ROW_H).build());
        addRenderableWidget(Button.builder(Component.translatable("dee.name.cancel"), b -> onClose())
                .bounds(boxX + boxW - half, buttonY, half, ROW_H).build());
    }

    private void fail(String key, Object... args) {
        status = Component.translatable(key, args);
        statusColor = COLOR_ERR;
    }

    private void save() {
        String name = TemplateStore.sanitize(nameBox.getValue());
        if (name == null) {
            fail("dee.library.bad_name");
            return;
        }
        if (GizmoEditor.selection().isEmpty()) {
            fail("dee.chat.no_selection");
            return;
        }
        if (TemplateStore.exists(name) && !name.equals(armedOverwrite)) {
            armedOverwrite = name;                  // 첫 클릭: 덮어써도 되는지 묻는다
            status = Component.translatable("dee.name.exists", name);
            statusColor = COLOR_WARN;
            return;
        }
        onClose();                                  // 화면을 먼저 닫고 저장한다 (결과는 채팅으로 알린다)
        EditorOps.saveTemplate(minecraft, name);
    }

    @Override
    public void tick() {
        super.tick();
        boolean now = EditorShortcuts.isDown(minecraft, ENTER)
                || EditorShortcuts.isDown(minecraft, ENTER_PAD);
        boolean fresh = now && !enterHeld;
        enterHeld = now;
        if (fresh) save();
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
        graphics.centeredText(font, title, width / 2, boxY - 34, 0xFFFFFFFF);
        graphics.centeredText(font, Component.translatable("dee.name.count", GizmoEditor.selection().size()),
                width / 2, boxY - 20, 0xFFA0A0A0);
        if (!status.getString().isEmpty()) {
            graphics.centeredText(font, status, width / 2, boxY + ROW_H + 8 + ROW_H + 8, statusColor);
        }
    }
}
