package com.dee.client;

import com.mojang.blaze3d.Blaze3D;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 템플릿 라이브러리. 지금 선택한 것을 이름 붙여 저장하고, 저장한 템플릿을 십자선 위치에 만들거나 지운다.
 * 파일은 config/dee_templates/*.mcfunction (TemplateStore 참고). 마우스 휠로 스크롤.
 */
public class TemplateLibraryScreen extends Screen {
    private static final int ROW_H = 20;
    private static final int PITCH = 24;
    /** 이름 입력칸의 y. 그 바로 아래(칸과 간격을 두고)에 저장/삭제 결과 문구 줄이 온다. */
    private static final int NAME_Y = 32;
    private static final int STATUS_Y = NAME_Y + ROW_H + 5;
    private static final int COLOR_OK = 0xFF55FF55;
    private static final int COLOR_ERR = 0xFFFF5555;

    private final List<Button> placeButtons = new ArrayList<>();
    private final List<Button> deleteButtons = new ArrayList<>();
    /** 폴더의 전체 목록. infos 는 여기서 검색어로 거른 것이다. */
    private List<TemplateStore.Info> allInfos = new ArrayList<>();
    private List<TemplateStore.Info> infos = new ArrayList<>();
    private EditBox nameBox;
    private EditBox searchBox;
    /** 검색어. 화면을 다시 만들어도(크기 변경 등) 남는다. */
    private String query = "";

    private int left;
    private int contentW;
    private int listTop;
    private int visibleRows;
    private int firstRow;

    /** 지우기를 한 번 눌러 "한 번 더 누르면 삭제" 상태가 된 템플릿 이름 */
    private String armedDelete;
    private Component status = Component.empty();
    private int statusColor = 0xFFA0A0A0;

    public TemplateLibraryScreen() {
        super(Component.translatable("dee.library.title"));
    }

    @Override
    protected void init() {
        placeButtons.clear();
        deleteButtons.clear();

        contentW = Math.min(width - 20, 360);
        left = (width - contentW) / 2;

        nameBox = addRenderableWidget(new EditBox(font, left, NAME_Y, contentW - 108, ROW_H, Component.empty()));
        nameBox.setMaxLength(60);
        nameBox.setHint(Component.translatable("dee.library.name_hint"));
        nameBox.setValue("template_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("MMdd_HHmm")));

        addRenderableWidget(Button.builder(Component.translatable("dee.library.save"), b -> save())
                .bounds(left + contentW - 104, NAME_Y, 104, ROW_H).build());

        int searchY = STATUS_Y + 12;
        searchBox = addRenderableWidget(new EditBox(font, left, searchY, contentW, ROW_H, Component.empty()));
        searchBox.setMaxLength(40);
        searchBox.setHint(Component.translatable("dee.library.search_hint"));
        searchBox.setValue(query);
        searchBox.setResponder(text -> {
            query = text;
            armedDelete = null;
            applyFilter();
        });

        listTop = searchY + ROW_H + 6; // 검색칸 아래로 목록을 시작한다
        int bottomY = height - 6 - ROW_H;
        int listBottom = bottomY - 18; // 아래에 미리보기 한 줄을 남긴다
        visibleRows = Math.max(1, (listBottom - listTop + 4) / PITCH);

        for (int i = 0; i < visibleRows; i++) {
            final int slot = i;
            placeButtons.add(addRenderableWidget(
                    Button.builder(Component.translatable("dee.library.place"), b -> place(slot))
                            .bounds(left + contentW - 130, 0, 64, ROW_H).build()));
            deleteButtons.add(addRenderableWidget(
                    Button.builder(Component.translatable("dee.library.delete"), b -> delete(slot))
                            .bounds(left + contentW - 62, 0, 62, ROW_H).build()));
        }

        // 아래 줄: [폴더 열기] [완료] 를 가운데 정렬로 나란히 둔다
        addRenderableWidget(Button.builder(Component.translatable("dee.library.open_folder"), b -> openFolder())
                .bounds(width / 2 - 104, bottomY, 100, ROW_H).build());
        addRenderableWidget(Button.builder(Component.translatable("dee.button.done"), b -> onClose())
                .bounds(width / 2 + 4, bottomY, 100, ROW_H).build());

        reload();
    }

    private void reload() {
        allInfos = TemplateStore.list();
        applyFilter();
    }

    /** 검색어(이름의 일부, 대소문자 무시)에 맞는 것만 남긴다. 폴더 이름으로도 찾을 수 있다. */
    private void applyFilter() {
        String q = query.trim().toLowerCase(java.util.Locale.ROOT);
        if (q.isEmpty()) {
            infos = allInfos;
        } else {
            infos = new ArrayList<>();
            for (TemplateStore.Info info : allInfos) {
                if (info.name().toLowerCase(java.util.Locale.ROOT).contains(q)) infos.add(info);
            }
        }
        firstRow = Math.min(firstRow, Math.max(0, infos.size() - visibleRows));
        relayout();
    }

    /** 스크롤 위치에 맞춰 보이는 줄의 버튼만 켠다. */
    private void relayout() {
        for (int i = 0; i < visibleRows; i++) {
            boolean visible = firstRow + i < infos.size();
            Button place = placeButtons.get(i);
            Button delete = deleteButtons.get(i);
            place.setVisible(visible); // 26.4: visible 필드가 protected 로 바뀜
            place.active = visible;
            delete.setVisible(visible);
            delete.active = visible;
            if (visible) {
                int y = listTop + i * PITCH;
                place.setY(y);
                delete.setY(y);
            }
        }
    }

    private void say(String key, int color, Object... args) {
        status = Component.translatable(key, args);
        statusColor = color;
    }

    private void save() {
        armedDelete = null;
        String name = TemplateStore.sanitize(nameBox.getValue());
        if (name == null) {
            say("dee.library.bad_name", COLOR_ERR);
            return;
        }
        if (GizmoEditor.selection().isEmpty()) {
            say("dee.chat.no_selection", COLOR_ERR);
            return;
        }
        if (EditorOps.saveTemplate(minecraft, name)) {
            say("dee.library.saved", COLOR_OK, name);
            reload();
        } else {
            say("dee.chat.template_failed", COLOR_ERR, name);
        }
    }

    /** 템플릿(프리셋)이 저장된 config/dee_templates 폴더를 OS 파일 탐색기로 연다. 폴더가 없으면 먼저 만든다. */
    private void openFolder() {
        armedDelete = null;
        Path dir = TemplateStore.dir();
        try {
            Files.createDirectories(dir); // 없는 채로 열면 일부 OS 에서 실패한다
            Blaze3D.openPath(dir);
        } catch (IOException | RuntimeException e) {
            say("dee.library.open_folder_failed", COLOR_ERR);
        }
    }

    private void place(int slot) {
        int index = firstRow + slot;
        if (index >= infos.size()) return;
        String name = infos.get(index).name();
        onClose();                                  // 화면을 먼저 닫고 (십자선이 가리키는 곳에) 만든다
        EditorOps.placeTemplate(minecraft, name);
    }

    private void delete(int slot) {
        int index = firstRow + slot;
        if (index >= infos.size()) return;
        String name = infos.get(index).name();
        if (!name.equals(armedDelete)) {
            armedDelete = name;                     // 첫 클릭: 확인을 기다린다
            return;
        }
        armedDelete = null;
        if (TemplateStore.delete(name)) say("dee.library.deleted", COLOR_OK, name);
        else say("dee.library.delete_failed", COLOR_ERR, name);
        reload();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        int max = Math.max(0, infos.size() - visibleRows);
        int next = Math.max(0, Math.min(max, firstRow - (int) Math.signum(verticalAmount)));
        if (next != firstRow) {
            firstRow = next;
            armedDelete = null;
            relayout();
        }
        return true;
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(null);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** 폭에 맞게 글자를 잘라 …을 붙인다. */
    private String fit(String text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text;
        String s = text;
        while (s.length() > 1 && font.width(s + "…") > maxWidth) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        // 26.4: 마우스 좌표/partial tick 인자가 사라지고 GuiGraphicsExtractor 가 직접 들고 있다.
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        super.extractRenderState(graphics);
        graphics.centeredText(font, title, width / 2, 6, 0xFFFFFFFF);
        graphics.centeredText(font, Component.translatable("dee.library.hint"), width / 2, 18, 0xFFA0A0A0);
        graphics.text(font, fit(status.getString(), contentW), left, STATUS_Y, statusColor, false);

        if (allInfos.isEmpty()) {
            graphics.centeredText(font, Component.translatable("dee.library.empty"), width / 2, listTop + 8, 0xFF808080);
        }
        int textW = contentW - 140;
        for (int i = 0; i < visibleRows; i++) {
            int index = firstRow + i;
            if (index >= infos.size()) break;
            TemplateStore.Info info = infos.get(index);
            int y = listTop + i * PITCH;
            if (info.name().equals(armedDelete)) {
                graphics.text(font, fit(Component.translatable("dee.library.confirm_delete").getString(), textW),
                        left, y + 6, COLOR_ERR, false);
            } else {
                String size = info.count() > 0
                        ? String.format(java.util.Locale.ROOT, " · %.1f×%.1f×%.1f", info.sx(), info.sy(), info.sz()) : "";
                graphics.text(font, fit(info.name() + "  (" + info.count() + size + ")", textW), left, y + 6, 0xFFE0E0E0, false);
            }
        }

        // 마우스를 올린 줄의 구성(미리보기)을 아래에 보여 준다
        int previewY = height - 6 - ROW_H - 14;
        for (int i = 0; i < visibleRows; i++) {
            int index = firstRow + i;
            if (index >= infos.size()) break;
            int y = listTop + i * PITCH;
            if (mouseX >= left && mouseX <= left + contentW && mouseY >= y && mouseY < y + ROW_H) {
                TemplateStore.Info info = infos.get(index);
                String types = info.types().isEmpty() ? "-" : info.types();
                graphics.text(font, fit(Component.translatable("dee.library.preview", types).getString(), contentW),
                        left, previewY, 0xFF808080, false);
                break;
            }
        }
        if (!allInfos.isEmpty() && infos.isEmpty()) {
            graphics.centeredText(font, Component.translatable("dee.library.no_match"), width / 2, listTop + 8, 0xFF808080);
        }
    }
}