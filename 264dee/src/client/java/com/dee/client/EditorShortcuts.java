package com.dee.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

/**
 * 에디터 모드의 편집 단축키. 다른 에디터와 같은 관습으로 Ctrl(다중 선택 키) / Shift 와 글자를 함께 쓴다.
 * 글자 키는 조작 설정(KeyMapping)에서 바꿀 수 있다. 아래는 기본값이다.
 *   Ctrl+Z 되돌리기 · Ctrl+Shift+Z / Ctrl+Y 다시 실행 · Ctrl+X 잘라내기 · Ctrl+C 복사 · Ctrl+V 붙여넣기
 *   (Ctrl+Z / Ctrl+Y 는 누르고 있으면 여러 단계를 연달아 실행한다)
 *   Ctrl+D 복제 · Ctrl+A 모두 선택 · Ctrl+G 그룹 · Ctrl+Shift+G 그룹 해제 · Delete 삭제
 *   Ctrl+S 템플릿으로 저장 (이름을 적는 창이 뜬다) · Ctrl+O 템플릿 라이브러리
 */
final class EditorShortcuts {
    private EditorShortcuts() {}

    /** 단축키 동작. 순서는 {@link #DEFAULT_KEYS} / {@link #NAMES} 와 같다. */
    private static final int UNDO = 0, REDO = 1, CUT = 2, COPY = 3, PASTE = 4, DUPLICATE = 5, SELECT_ALL = 6,
            GROUP = 7, DELETE = 8, SAVE = 9, LIBRARY = 10, HELP = 11, ALIGN = 12, AXIS_SPACE = 13, ARRAY = 14, PIVOT = 15;
    private static final int[] DEFAULT_KEYS = {
            InputConstants.KEY_Z, InputConstants.KEY_Y, InputConstants.KEY_X, InputConstants.KEY_C,
            InputConstants.KEY_V, InputConstants.KEY_D, InputConstants.KEY_A, InputConstants.KEY_G,
            InputConstants.KEY_DELETE, InputConstants.KEY_S, InputConstants.KEY_O, InputConstants.KEY_H,
            InputConstants.KEY_T, InputConstants.KEY_R, InputConstants.KEY_B, InputConstants.KEY_P
    };
    private static final String[] NAMES = {
            "undo", "redo", "cut", "copy", "paste", "duplicate", "select_all",
            "group", "delete", "save_template", "template_library", "help", "align", "axis_space", "array", "pivot"
    };
    private static final int COUNT = NAMES.length;
    /** 조작 설정에 등록된 단축키. register() 전에는 null. */
    private static KeyMapping[] mappings;

    /** 클라이언트 초기화 때 한 번 부른다. 단축키를 조작 설정에 등록한다. (번역 키: key.dee.<이름>) */
    static void register(KeyMapping.Category category) {
        mappings = new KeyMapping[COUNT];
        for (int i = 0; i < COUNT; i++) {
            mappings[i] = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                    "key.dee." + NAMES[i], InputConstants.Type.KEYBOARD, DEFAULT_KEYS[i], category));
        }
    }

    private static boolean down(int action) {
        return mappings != null && mappings[action].isDown();
    }

    /** 지난 틱에 눌려 있었는지. 새로 눌린 순간만 한 번 처리하기 위해 기억한다. */
    private static final boolean[] held = new boolean[COUNT];
    /** 계속 눌러 온 틱 수. Ctrl+Z / Ctrl+Y 를 누르고 있으면 여러 단계를 연달아 되돌리거나 다시 실행하는 데 쓴다. */
    private static final int[] holdTicks = new int[COUNT];
    private static final int REPEAT_DELAY = 8;  // 0.4초 뒤부터
    private static final int REPEAT_EVERY = 2;  // 0.1초마다 한 단계

    /** 숫자 키(윗줄 0~9, 키패드 0~9)가 하나라도 눌려 있는지. */
    private static boolean digitDown(Minecraft client) {
        int[] keys = {
                InputConstants.KEY_0, InputConstants.KEY_1, InputConstants.KEY_2, InputConstants.KEY_3, InputConstants.KEY_4,
                InputConstants.KEY_5, InputConstants.KEY_6, InputConstants.KEY_7, InputConstants.KEY_8, InputConstants.KEY_9,
                InputConstants.KEY_NUMPAD0, InputConstants.KEY_NUMPAD1, InputConstants.KEY_NUMPAD2, InputConstants.KEY_NUMPAD3,
                InputConstants.KEY_NUMPAD4, InputConstants.KEY_NUMPAD5, InputConstants.KEY_NUMPAD6, InputConstants.KEY_NUMPAD7,
                InputConstants.KEY_NUMPAD8, InputConstants.KEY_NUMPAD9
        };
        for (int k : keys) if (isDown(client, k)) return true;
        return false;
    }

    /** 물리 키가 눌려 있는지. (26.3 의 InputConstants.isKeyDown(int) 를 그대로 쓴다) */
    static boolean isDown(Minecraft client, int key) {
        return InputConstants.isKeyDown(key);
    }

    private static boolean helpHeld;

    /** 도움말 키(기본 H)가 이번 틱에 새로 눌렸는지. (도움말 토글용) */
    static boolean helpPressed(Minecraft client) {
        boolean now = down(HELP);
        boolean fresh = now && !helpHeld;
        helpHeld = now;
        return fresh;
    }

    /**
     * 편집 단축키의 "Ctrl" 이자 다중 선택 키. 둘은 같은 키(조작 설정의 "다중 선택" 키바인딩)를 쓴다.
     * 같은 키를 쓰는 바닐라 동작(기본 Ctrl = 달리기)과 겹쳐 isDown 이 안 올 수 있어서,
     * 바인딩이 기본값(왼쪽 Ctrl)이면 물리 키도 함께 본다.
     */
    static boolean ctrlDown(Minecraft client) {
        KeyMapping multi = DisplayEditClient.MULTI_SELECT;
        if (multi == null) return false;
        return multi.isDown() || (multi.isDefault() && isDown(client, InputConstants.KEY_LCONTROL));
    }

    /** 다중 선택 키를 누르는 동안 막는 바닐라 이동 키. (Ctrl+A / Ctrl+D 가 플레이어를 움직이지 않게) */
    private static KeyMapping[] movementKeys(Minecraft client) {
        return new KeyMapping[]{
                client.options.keyUp, client.options.keyDown, client.options.keyLeft, client.options.keyRight,
                client.options.keyJump, client.options.keyShift, client.options.keySprint
        };
    }

    private static boolean suppressing;

    /**
     * 에디터 모드에서 다중 선택 키를 누르고 있으면 이동/점프/웅크리기/달리기 입력을 끈다.
     * 틱 시작(바닐라 입력 처리 전)에 매 틱 불러야 한다. 단축키는 물리 키를 직접 읽으므로 영향이 없다.
     */
    static void suppressMovement(Minecraft client, boolean modifierHeld) {
        if (modifierHeld) {
            suppressing = true;
            for (KeyMapping k : movementKeys(client)) k.setDown(false);
            // Ctrl 을 누른 채 L 을 눌러도 바닐라 발전 화면이 열리지 않게 눌림을 비운다
            while (client.options.keyAdvancements.consumeClick()) { /* 소비 */ }
        } else {
            releaseMovement();
        }
    }

    /** 막았던 키를 실제 키보드 상태에 맞춰 되돌린다. (Ctrl 을 뗄 때 / 에디터 모드가 끝날 때 / UI 가 열릴 때) */
    static void releaseMovement() {
        if (!suppressing) return;
        suppressing = false;
        KeyMapping.setAll();
    }

    static boolean shiftDown(Minecraft client) {
        return isDown(client, InputConstants.KEY_LSHIFT) || isDown(client, InputConstants.KEY_RSHIFT);
    }

    /**
     * 눌림 상태만 맞춰 둔다. UI 가 열려 있거나 드래그 중처럼 단축키를 처리하지 않는 동안에도 호출해야,
     * 그때 누르고 있던 키가 나중에 "새로 눌림"으로 잘못 처리되지 않는다.
     */
    static void sync(Minecraft client) {
        for (int i = 0; i < COUNT; i++) {
            held[i] = down(i);
            holdTicks[i] = 0;
        }
    }

    /** 이번 틱에 새로 눌린 단축키를 처리한다. */
    static void poll(Minecraft client) {
        boolean ctrl = ctrlDown(client);
        boolean shift = shiftDown(client);
        for (int i = 0; i < COUNT; i++) {
            if (i == HELP) continue; // 도움말은 helpPressed 가 따로 처리한다
            boolean now = down(i);
            boolean fresh = now && !held[i];
            boolean repeat = false;
            if (now && held[i]) {
                holdTicks[i]++;
                repeat = (i == UNDO || i == REDO)
                        && holdTicks[i] >= REPEAT_DELAY && (holdTicks[i] - REPEAT_DELAY) % REPEAT_EVERY == 0;
            } else {
                holdTicks[i] = 0;
            }
            held[i] = now;
            if (!fresh && !repeat) continue;

            if (i == DELETE) {
                if (!ctrl) EditorOps.deleteSelection(client, false);
                continue;
            }
            if (i == AXIS_SPACE) {
                // 숫자 키(핫바 1~9, 키패드)는 이동/회전/크기 모드 전환 전용이라 축 기준 전환에는 쓰지 않는다
                if (!ctrl && !digitDown(client)) GizmoEditor.toggleAxisSpace();
                continue;
            }
            if (!ctrl) continue;
            switch (i) {
                case UNDO -> {
                    if (shift) EditorOps.redo(client);
                    else EditorOps.undo(client);
                }
                case REDO -> EditorOps.redo(client);
                case CUT -> EditorOps.deleteSelection(client, true);
                case COPY -> EditorOps.copy(client);
                case PASTE -> EditorOps.paste(client);
                case DUPLICATE -> EditorOps.duplicate(client);
                case SELECT_ALL -> GizmoEditor.selectAllNearby(client);
                case GROUP -> {
                    if (shift) GizmoEditor.ungroupSelection();
                    else GizmoEditor.groupSelection();
                }
                case SAVE -> {
                    EditorOps.promptSaveTemplate(client);
                    if (client.gui.screen() != null) return; // 이름 입력 창이 열렸으면 이번 틱의 나머지 처리는 하지 않는다
                }
                case ALIGN -> GizmoEditor.alignOrDistribute(client, shift);
                case PIVOT -> GizmoEditor.setCustomPivot(client, shift);
                case ARRAY -> {
                    client.gui.setScreen(new ArrayToolScreen());
                    return; // 화면이 열렸으니 이번 틱의 나머지 처리는 하지 않는다
                }
                case LIBRARY -> {
                    client.gui.setScreen(new TemplateLibraryScreen());
                    return; // 화면이 열렸으니 이번 틱의 나머지 처리는 하지 않는다
                }
                default -> { }
            }
        }
    }
}
