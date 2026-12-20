package com.dee.client;

import com.dee.EntityNbt;
import static com.dee.client.GizmoMath.angleOf;
import static com.dee.client.GizmoMath.basis;
import static com.dee.client.GizmoMath.clamp;
import static com.dee.client.GizmoMath.lineParam;
import static com.dee.client.GizmoMath.rayPlane;
import static com.dee.client.GizmoMath.rayPointDistance;
import static com.dee.client.GizmoMath.snap;
import static com.dee.client.GizmoMath.wrap;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.math.Transformation;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 인게임 기즈모 에디터 모드. (블렌더의 이동/회전/크기 기즈모와 같은 방식)
 *
 * - 마우스는 잡힌 채로 그대로이고, 십자선(화면 정중앙)이 핸들에 닿으면 강조된다. 좌클릭을 누른 채 시선을 움직이면 드래그.
 * - 기즈모는 월드 렌더가 아니라 HUD 에 3D -> 2D 투영으로 그린다. (월드 렌더 API 는 버전마다 크게 바뀌어서 HUD API 만 쓴다)
 * - 드래그 중에는 클라이언트 엔티티에만 미리보기로 적용하고, 마우스를 놓을 때 명령 1~2개만 서버로 보낸다.
 *   (드래그 도중 명령을 계속 보내면 채팅 스팸 제한에 걸려 강퇴당한다)
 *
 * 조작: 1/2/3 = 이동/회전/크기, 좌클릭 드래그 = 조작, 드래그 중 우클릭 = 취소,
 *       엔티티를 바라보고 좌클릭 = 선택, 다중 선택 키(기본 Ctrl, 조작 설정에서 변경) + 좌클릭 = 선택에 추가/제거 (여러 개 선택),
 *       우클릭 / G(에디터 열기 키) = 편집 UI + 파트 목록 (G 는 바라보는 게 없으면 새로 만들기), ESC = 종료
 *
 * 수치 입력: 핸들에 십자선을 맞추고 Enter (또는 드래그 중 숫자 입력) -> [x, y, z] 세 칸을 방향키(←/→)/Tab 으로 넘기며 모두 입력.
 *       이동 = 월드 축 이동량(칸), 회전 = 엔티티 축 회전각(도), 크기 = 축별 배율. Enter 확정, 우클릭 취소.
 * 정밀 조작: 드래그 중 다중 선택 키(기본 Ctrl)를 누르고 있으면 스냅 (이동 0.5칸 / 회전 15° / 크기 ×0.25), Shift 를 더하면 세밀 스냅 (0.1칸 / 5° / ×0.05).
 *       드래그 중 숫자(0-9 . -)를 치면 값을 직접 입력 (이동: 칸, 회전: 도, 크기: 배율). Backspace 로 지우고 Enter 로 확정, 우클릭으로 취소.
 *
 * 여러 개를 선택하면(또는 그룹을 선택하면) 선택된 것들의 중심에 기즈모가 하나 놓이고, 하나인 것처럼 이동/회전/크기가 적용된다.
 * 그룹은 DisplayGroups 에 저장되고, 그룹의 엔티티를 하나만 클릭해도 그룹 전체가 선택된다.
 */
final class GizmoEditor {
    private GizmoEditor() {}

    enum Mode { MOVE, ROTATE, SCALE }

    /** X, Y, Z 축 핸들과 가운데 핸들(이동: 화면 평면 이동 / 크기: 균등 크기) */
    private enum Part { X, Y, Z, CENTER }

    /** 화살표 길이 = 카메라까지 거리 × 이 값. (화면에서 항상 비슷한 크기로 보이게) */
    private static final double ARM = 0.2;
    private static final double NEAR = GizmoView.NEAR;
    private static final float DEG = (float) (Math.PI / 180.0);

    private static final int[] AXIS_COLOR = {0xFFE5484D, 0xFF46A758, 0xFF3E63DD};
    private static final int COLOR_HOT = 0xFFFFE066;
    private static final int COLOR_WHITE = 0xFFFFFFFF;
    private static final int COLOR_GROUP = 0xFF55FFFF;
    /** 윤곽선을 그릴 선택 멤버 수의 상한 / 한 프레임에 모서리를 새로 계산하는 수의 상한 */
    private static final int OUTLINE_MAX = 48;
    private static final int OUTLINE_BUDGET = 6;

    private static boolean active;
    private static Mode mode = Mode.MOVE;

    private static UUID selectedId;
    private static Display selected;
    private static Pose pose;
    private static Drag drag;

    /** 선택된 엔티티 전체의 UUID (선택한 순서). selectedId 는 그중 "대표" 하나. */
    private static final Set<UUID> selIds = new LinkedHashSet<>();
    /** selIds 중 지금 클라이언트에 있는 엔티티. 2개 이상이면 다중 선택 모드. */
    private static final List<Display> members = new ArrayList<>();
    /** 다중 드래그 시작 시점의 각 멤버 포즈 / 마지막으로 미리보기에 반영한 포즈 (members 와 같은 순서) */
    private static Pose[] memberStart;
    private static Pose[] memberPreviewed;
    /** 드래그 시작 시점의 엔티티 모습(되돌리기 기록용). 단일이면 1개, 다중이면 members 와 같은 순서 */
    private static List<EntitySnapshot> dragBefore;
    /** 서버로 보낼 명령 대기열. 여러 엔티티를 한꺼번에 놓을 때 명령을 틱마다 나눠 보낸다. */
    private static final Deque<String> outbox = new ArrayDeque<>();
    /** true 면 드래그 중 회전/크기(transformation)도 클라이언트 엔티티에 실시간으로 반영한다. 문제가 생기면 false 로 */
    private static final boolean LIVE_TRANSFORM_PREVIEW = true;
    /** 스냅 간격 (일반 / 세밀). 이동은 칸, 회전은 도, 크기는 배율. */
    /** 이번 틱에 다중 선택 키(Ctrl) / Shift 가 눌려 있는지. 드래그 중 스냅 여부를 정한다. */
    private static boolean snapOn;
    private static boolean snapFine;
    /**
     * 드래그 중 숫자 입력에 쓰는 물리 키. 인덱스 규칙은 typeChar() 와 같다:
     * 0-9, '.', '-', Backspace, Enter, 키패드 0-9, 키패드 '.', '-', Enter.
     */
    private static final int[] TYPE_KEYS = buildTypeKeys();
    private static final boolean[] typedHeld = new boolean[TYPE_KEYS.length];

    /** SDL 스캔코드. InputConstants 에는 키패드 '.' / '-' 상수가 없어서 값을 직접 쓴다. (KEY_NUMPADENTER = 88 과 같은 체계) */
    private static final int KEY_NUMPAD_MINUS = 86;
    private static final int KEY_NUMPAD_PERIOD = 99;

    private static int[] buildTypeKeys() {
        return new int[]{
                InputConstants.KEY_0, InputConstants.KEY_1, InputConstants.KEY_2, InputConstants.KEY_3, InputConstants.KEY_4,
                InputConstants.KEY_5, InputConstants.KEY_6, InputConstants.KEY_7, InputConstants.KEY_8, InputConstants.KEY_9,
                InputConstants.KEY_PERIOD, InputConstants.KEY_MINUS, InputConstants.KEY_BACKSPACE, InputConstants.KEY_RETURN,
                InputConstants.KEY_NUMPAD0, InputConstants.KEY_NUMPAD1, InputConstants.KEY_NUMPAD2, InputConstants.KEY_NUMPAD3,
                InputConstants.KEY_NUMPAD4, InputConstants.KEY_NUMPAD5, InputConstants.KEY_NUMPAD6, InputConstants.KEY_NUMPAD7,
                InputConstants.KEY_NUMPAD8, InputConstants.KEY_NUMPAD9,
                KEY_NUMPAD_PERIOD, KEY_NUMPAD_MINUS, InputConstants.KEY_NUMPADENTER,
                InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT, InputConstants.KEY_TAB
        };
    }

    /** i 번째 입력 키가 지금 눌려 있는지. 상수를 못 찾은 키는 항상 false. */
    private static boolean typeDown(Minecraft client, int i) {
        return EditorShortcuts.isDown(client, TYPE_KEYS[i]);
    }
    /** 드래그 중 클라이언트 엔티티에 마지막으로 반영한 포즈. null 이면 드래그 중이 아니다. */
    private static Pose previewed;

    private static Part hoverPart;
    /**
     * 축 기준 전환. 꺼짐(기본): 이동 = 월드 축, 회전 = 엔티티 축. 켜짐: 이동 = 엔티티(로컬) 축, 회전 = 월드 축.
     * 크기 조절은 항상 로컬 축이다. 에디터를 나가면 꺼진다.
     */
    private static boolean altSpace;
    /** 사용자가 정한 피벗(월드 좌표). null 이면 선택에서 자동으로 구한다. 에디터를 나가면 지워진다. */
    private static Vec3 customPivot;
    private static Display hoverEntity;
    /** 시선이 닿는 디스플레이 전체(가까운 순). 겹쳐 있으면 클릭할 때마다 다음 것을 고르는 데 쓴다. */
    private static List<Display> hoverStack = List.of();
    private static int syncTick;
    /** 마우스를 놓은 직후, 서버 반영이 오기 전에 옛 값을 다시 읽지 않도록 쉬는 틱 수 */
    private static int holdRefresh;
    /** 지난 틱 이후 render() 가 실행됐는지. (HUD 가 숨겨지면 render 가 호출되지 않는다) */
    private static boolean renderedSinceTick;
    /** H 로 켜고 끄는 상세 도움말 표시 여부 */
    private static boolean showHelp;
    private static int missingTicks;

    // ------------------------------------------------------------------
    // 진입 / 종료
    // ------------------------------------------------------------------

    static boolean isActive() {
        return active;
    }

    static Display selected() {
        return selected;
    }

    /**
     * 편집이 일어날 때마다(명령을 보내거나, 미리보기를 적용하거나, 편집 동작이 끝날 때) 올라가는 번호.
     * DisplayEditClient 가 선택 영역 캐시를 이 번호가 바뀌면 버린다. (그래서 캐시를 길게 둘 수 있다)
     */
    private static int editEpoch;

    static int editEpoch() {
        return editEpoch;
    }

    /** 기즈모를 드래그하는 중인지. */
    static boolean isDragging() {
        return drag != null;
    }

    /** 이미 있는 디스플레이로 에디터 모드를 시작한다. (그룹에 속해 있으면 그룹 전체가 선택된다) */
    static void begin(Display target) {
        active = true;
        drag = null;
        missingTicks = 0;
        selIds.clear();
        members.clear();
        selectOnly(target);
    }

    /** 선택 없이 에디터 모드만 시작한다. (바라보는 디스플레이가 없을 때 첫 G) 이후 G 를 한 번 더 누르면 새로 만들기 UI 가 열린다. */
    static void beginEmpty() {
        active = true;
        drag = null;
        missingTicks = 0;
        selIds.clear();
        members.clear();
        selected = null;
        selectedId = null;
        pose = null;
    }

    /** 방금 summon 한 엔티티(UUID 만 알고 있음)로 시작한다. 클라이언트에 나타날 때까지 기다린다. */
    static void beginPending(UUID id) {
        active = true;
        drag = null;
        selected = null;
        pose = null;
        members.clear();
        selIds.clear();
        selIds.add(id);
        selectedId = id;
        missingTicks = 0;
    }

    static void exit() {
        if (drag != null && pose != null) {
            // 드래그 도중에 끝나면 미리보기를 원래대로 되돌린다
            if (isMulti() && memberStart != null) {
                restoreMembers();
            } else if (selected != null) {
                pose = drag.start;
                applyPreview(pose);
            }
        }
        previewed = null;
        memberStart = null;
        memberPreviewed = null;
        dragBefore = null;
        EditorShortcuts.releaseMovement(); // 다중 선택 키로 막아 둔 이동 키를 되돌린다
        showHelp = false;
        active = false;
        drag = null;
        selected = null;
        selectedId = null;
        selIds.clear();
        members.clear();
        pose = null;
        hoverPart = null;
        hoverEntity = null;
        altSpace = false;
        customPivot = null;
        DisplayGroups.flush();
    }

    /** 이동/회전의 축 기준을 월드 <-> 로컬로 바꾼다. 드래그 중에는 바꾸지 않는다. */
    static void toggleAxisSpace() {
        if (!active || drag != null) return;
        altSpace = !altSpace;
    }

    // ---- 선택 ----

    private static boolean isMulti() {
        return members.size() >= 2;
    }

    /** 이 엔티티의 선택 단위: 그룹에 속해 있으면 그룹 전체, 아니면 자기 자신. */
    private static Set<UUID> unitOf(UUID id) {
        Set<UUID> unit = new LinkedHashSet<>();
        DisplayGroups.Group g = DisplayGroups.groupOf(id);
        if (g != null) {
            unit.addAll(g.members);
        }
        unit.add(id);
        return unit;
    }

    /** 이 엔티티(또는 그 그룹)만 선택한다. */
    private static void selectOnly(Display target) {
        UUID id = target.getUUID();
        Set<UUID> next = unitOf(id);
        if (!members.isEmpty() && next.equals(selIds)) {
            selectedId = id;          // 이미 같은 선택이면 대표만 바꾼다
            reselectPrimary();
            return;
        }
        selIds.clear();
        selIds.addAll(next);
        selectedId = id;
        members.clear();
        resolveNow();
    }

    /** Ctrl + 클릭: 이 엔티티(그룹이면 그룹 전체)를 선택에 넣거나 뺀다. */
    /**
     * 클릭으로 하나를 고른다. 시선에 디스플레이가 겹쳐 있고(샌드위치처럼 쌓인 경우) 그중 하나가 이미 선택돼 있으면,
     * 같은 곳을 다시 클릭할 때마다 그 뒤의 다음 디스플레이로 넘어간다. (끝까지 가면 맨 앞으로 돌아온다)
     * 그룹은 통째로 선택되므로 이미 선택된 것(같은 그룹)은 건너뛴다.
     */
    private static void selectOrCycle(Display hovered, List<Display> stack) {
        if (stack.size() > 1) {
            int at = -1;
            for (int i = 0; i < stack.size(); i++) {
                if (selIds.contains(stack.get(i).getUUID())) {
                    at = i;
                    break;
                }
            }
            if (at >= 0) {
                for (int k = 1; k < stack.size(); k++) {
                    Display next = stack.get((at + k) % stack.size());
                    if (!selIds.contains(next.getUUID())) {
                        selectOnly(next);
                        return;
                    }
                }
                return; // 후보가 전부 이미 선택돼 있다
            }
        }
        selectOnly(hovered);
    }

    private static void toggle(Display target) {
        UUID id = target.getUUID();
        Set<UUID> unit = unitOf(id);
        if (selIds.contains(id)) {
            selIds.removeAll(unit);
            if (selectedId == null || !selIds.contains(selectedId)) {
                selectedId = selIds.isEmpty() ? null : selIds.iterator().next();
            }
        } else {
            selIds.addAll(unit);
            selectedId = id;
        }
        members.clear();
        resolveNow();
    }

    private static void reselectPrimary() {
        for (Display m : members) {
            if (m.getUUID().equals(selectedId)) {
                selected = m;
                return;
            }
        }
    }

    private static void resolveNow() {
        Minecraft c = Minecraft.getInstance();
        if (c.level != null && c.player != null) resolveSelection(c, c.player);
    }

    /**
     * 편집 UI 를 연다. (G / 우클릭 공통)
     * 이미 선택된 것을 가리키면 선택은 그대로 두고(파트 목록에 선택 전체가 나온다), 아니면 이것(또는 그 그룹)만 선택한다.
     */
    static void openFor(Minecraft client, Display target) {
        if (selIds.contains(target.getUUID())) {
            selectedId = target.getUUID();
            reselectPrimary();
        } else {
            selectOnly(target);
        }
        DisplayEditClient.openEditorScreen(client, target);
    }

    // ---- 편집 화면(파트 목록)이 쓰는 것들 ----

    /** 지금 선택에 포함된(클라이언트에 있는) 엔티티의 UUID. 파트 목록용. */
    static List<UUID> partIds() {
        List<UUID> out = new ArrayList<>(members.size());
        for (Display m : members) out.add(m.getUUID());
        return out;
    }

    /** 지금 선택이 정확히 하나의 그룹이면 그 그룹. */
    static DisplayGroups.Group selectionGroup() {
        return DisplayGroups.exactGroup(selIds);
    }

    static void groupSelection() {
        EditorOps.group(Minecraft.getInstance(), new ArrayList<>(selIds));
    }

    static void ungroupSelection() {
        EditorOps.ungroup(Minecraft.getInstance(), selectionGroup());
    }

    // ---- 편집 동작(EditorOps)이 쓰는 것들 ----

    /** 서버로 보낼 명령을 대기열에 넣는다. (순서가 지켜진다) */
    static void send(String command) {
        editEpoch++;
        outbox.add(command);
    }

    /** 편집 동작 직후: 서버가 바꾼 값이 클라이언트에 반영될 때까지 기즈모가 값을 다시 읽지 않게 잠시 둔다. */
    static void afterOp() {
        editEpoch++;
        holdRefresh = Math.max(holdRefresh, 10 + outbox.size() / DeeSettings.outboxPerTick);
        syncTick = 0;
    }

    /** 지금 선택에 포함된(클라이언트에 있는) 엔티티들. */
    static List<Display> selection() {
        return new ArrayList<>(members);
    }

    /** 선택의 기즈모 중심. 선택이 없으면 null. */
    static Vec3 selectionPivot() {
        if (pose == null) return null;
        return customPivot != null ? customPivot : pivot(pose);
    }

    /**
     * 피벗을 십자선이 가리키는 곳으로 정한다(clear 면 해제). 다중 선택의 기즈모 중심(회전·크기 기준)이 되고,
     * 복사·복제·템플릿 저장·배열 도구의 기준점으로도 쓰인다. 단일 선택의 기즈모는 엔티티 자신을 기준으로 한다.
     */
    static void setCustomPivot(Minecraft client, boolean clear) {
        if (!active || drag != null) return;
        customPivot = clear ? null : EditorOps.cursorTarget(client);
        if (pose != null) rebuildFrame();
        DisplayEditClient.chat(client, clear
                ? Component.translatable("dee.chat.pivot_cleared")
                : Component.translatable("dee.chat.pivot_set",
                String.format(Locale.ROOT, "%.2f %.2f %.2f", customPivot.x, customPivot.y, customPivot.z)));
    }

    /** 선택을 이 UUID 들로 바꾼다. 아직 클라이언트에 나타나지 않은 것은 나타날 때까지 기다린다. */
    static void selectIds(Collection<UUID> ids) {
        drag = null;
        previewed = null;
        memberStart = null;
        memberPreviewed = null;
        dragBefore = null;
        selIds.clear();
        selIds.addAll(ids);
        selectedId = selIds.isEmpty() ? null : selIds.iterator().next();
        members.clear();
        missingTicks = 0;
        resolveNow();
    }

    /** 선택에서 이 UUID 들을 뺀다. */
    static void deselect(Collection<UUID> ids) {
        selIds.removeAll(ids);
        if (selectedId == null || !selIds.contains(selectedId)) {
            selectedId = selIds.isEmpty() ? null : selIds.iterator().next();
        }
        members.clear();
        resolveNow();
    }

    /** Ctrl+A 로 고르는 거리(칸). 화면에 보여도 이보다 멀면 제외한다. */
    private static final double SELECT_ALL_RANGE = 32.0;

    /**
     * 선택한 것을 한 축으로 정렬하거나(기본) 균등 분배한다(distribute). 축은 마우스를 올려 둔 기즈모 축(X/Y/Z)이다.
     * 엔티티 위치(Pos)를 기준으로 하며 월드 축을 쓴다. 정렬은 평균 위치로 모으고, 분배는 양 끝을 고정한 채
     * 사이를 같은 간격으로 편다. 되돌리기에 기록된다.
     */
    static void alignOrDistribute(Minecraft client, boolean distribute) {
        if (!active || drag != null) return;
        List<Display> sel = selection();
        int need = distribute ? 3 : 2;
        if (sel.size() < need) {
            DisplayEditClient.chat(client, Component.translatable(
                    distribute ? "dee.chat.distribute_need" : "dee.chat.align_need"));
            return;
        }
        if (hoverPart == null || hoverPart == Part.CENTER) {
            DisplayEditClient.chat(client, Component.translatable("dee.chat.align_axis"));
            return;
        }
        int axis = hoverPart.ordinal();

        List<EntitySnapshot> before = new ArrayList<>();
        for (Display d : sel) before.add(EntitySnapshot.of(d));

        double[] target = new double[before.size()];
        if (distribute) {
            Integer[] order = new Integer[before.size()];
            for (int i = 0; i < order.length; i++) order[i] = i;
            java.util.Arrays.sort(order, java.util.Comparator.<Integer>comparingDouble(i -> coord(before.get(i).pos, axis)));
            double lo = coord(before.get(order[0]).pos, axis);
            double hi = coord(before.get(order[order.length - 1]).pos, axis);
            for (int k = 0; k < order.length; k++) {
                target[order[k]] = lo + (hi - lo) * k / (order.length - 1);
            }
        } else {
            double sum = 0;
            for (EntitySnapshot s : before) sum += coord(s.pos, axis);
            java.util.Arrays.fill(target, sum / before.size());
        }

        List<EntitySnapshot> after = new ArrayList<>();
        boolean changed = false;
        for (int i = 0; i < before.size(); i++) {
            Vec3 p = before.get(i).pos;
            Vec3 np = switch (axis) {
                case 0 -> new Vec3(target[i], p.y, p.z);
                case 1 -> new Vec3(p.x, target[i], p.z);
                default -> new Vec3(p.x, p.y, target[i]);
            };
            after.add(before.get(i).with(np, null));
            if (np.distanceToSqr(p) > 1.0E-10) {
                changed = true;
                outbox.add(String.format(Locale.ROOT, "tp %s %.5f %.5f %.5f", before.get(i).id, np.x, np.y, np.z));
            }
        }
        if (!changed) return;
        EditorOps.recordTransform(Component.translatable(distribute ? "dee.history.distribute" : "dee.history.align"), before, after);
        DisplayEditClient.chat(client, Component.translatable(distribute ? "dee.chat.distributed" : "dee.chat.aligned",
                sel.size(), "XYZ".substring(axis, axis + 1)));
        holdRefresh = 10 + outbox.size() / DeeSettings.outboxPerTick;
    }

    private static double coord(Vec3 v, int axis) {
        return axis == 0 ? v.x : axis == 1 ? v.y : v.z;
    }

    /**
     * Ctrl+A: 카메라 화면 안에 보이는 가까운(32칸) 디스플레이를 선택한다. 그룹이면 그룹 전체가 들어간다.
     * "보인다"는 디스플레이의 위치가 화면 영역 안에 있다는 뜻이다. (블록 뒤에 가려졌는지는 보지 않는다)
     */
    static void selectAllNearby(Minecraft client) {
        if (client.level == null || client.player == null) return;
        GizmoView v = GizmoView.of(client, client.player, 1.0f);
        Vec3 eye = v.eye();
        List<Display> all = client.level.getEntitiesOfClass(
                Display.class, client.player.getBoundingBox().inflate(SELECT_ALL_RANGE), d -> {
                    if (d.position().distanceToSqr(eye) > SELECT_ALL_RANGE * SELECT_ALL_RANGE) return false;
                    double[] sc = v.project(d.position());
                    return sc != null && sc[0] >= 0 && sc[0] <= v.w() && sc[1] >= 0 && sc[1] <= v.h();
                });
        if (all.isEmpty()) return;
        Set<UUID> next = new LinkedHashSet<>();
        for (Display d : all) next.addAll(unitOf(d.getUUID()));
        selectIds(next);
    }

    /** 가까운 곳에서 UUID 로 디스플레이를 찾는다. 없으면 null. */
    static Display find(Minecraft client, UUID id) {
        if (client.level == null || client.player == null) return null;
        List<Display> found = client.level.getEntitiesOfClass(
                Display.class, client.player.getBoundingBox().inflate(64.0), d -> d.getUUID().equals(id));
        return found.isEmpty() ? null : found.get(0);
    }

    /** 대기 중인 명령을 틱마다 조금씩 보낸다. (매 클라이언트 틱에 호출) */
    static void flush(Minecraft client) {
        if (outbox.isEmpty()) return;
        var handler = client.getConnection();
        if (handler == null) {
            outbox.clear();
            return;
        }
        DisplayEditClient.warnIfNoCommandPermission(client);
        for (int i = 0; i < DeeSettings.outboxPerTick && !outbox.isEmpty(); i++) {
            handler.sendCommand(outbox.poll());
        }
    }

    /**
     * 선택을 다시 읽는 간격(틱). 다중 선택은 멤버마다 NBT 를 저장해야 해서 많을수록 드물게 읽는다. (4틱 ~ 최대 20틱)
     * 편집 직후에는 afterOp 가 따로 처리하므로 값이 늦게 반영되는 일은 없다.
     */
    private static int syncInterval() {
        return members.size() < 2 ? 4 : Math.min(20, 4 + members.size() / 4);
    }

    /** 엔티티의 현재 상태를 다시 읽는다. (UI 에서 적용한 값, 서버가 보정한 값을 반영) */
    private static void refresh() {
        rebuildFrame();
    }

    /** members 가 바뀌었거나 값을 새로 읽어야 할 때: 대표 엔티티와 기즈모 기준 포즈를 다시 만든다. */
    private static void rebuildFrame() {
        if (members.isEmpty()) {
            selected = null;
            pose = null;
            return;
        }
        Display primary = members.get(0);
        for (Display m : members) {
            if (m.getUUID().equals(selectedId)) {
                primary = m;
                break;
            }
        }
        selected = primary;
        selectedId = primary.getUUID();
        pose = members.size() == 1 ? readPose(EntityNbt.save(primary)) : framePose();
    }

    /** 다중 선택의 기즈모 기준: 멤버들의 피벗(블록은 중심) 평균에 놓고, 회전/크기는 항등. */
    private static Pose framePose() {
        Vec3 sum = Vec3.ZERO;
        for (Display m : members) {
            sum = sum.add(pivotOf(m instanceof Display.BlockDisplay, readPose(EntityNbt.save(m))));
        }
        Pose p = new Pose();
        p.pos = customPivot != null ? customPivot : sum.scale(1.0 / members.size());
        return p;
    }

    // ------------------------------------------------------------------
    // 틱: 입력 처리 (DisplayEditClient 의 START_CLIENT_TICK 에서 호출)
    // ------------------------------------------------------------------

    static void tick(Minecraft client, Player player, Display hovered, List<Display> stack) {
        if (!active) return;

        // ESC: 바닐라가 일시정지 메뉴를 먼저 열어 버리므로, 그걸 감지해서 에디터 모드를 끝낸다
        if (client.gui.screen() instanceof PauseScreen) {
            client.gui.setScreen(null);
            exit();
            DisplayEditClient.chat(client, Component.translatable("dee.chat.gizmo_exit"));
            return;
        }
        if (!player.isCreative()) {
            exit();
            return;
        }
        // UI / 인벤토리 등이 열려 있으면 입력은 그쪽 것. 닫히면 자동으로 에디터 모드로 돌아온다
        if (client.gui.screen() != null) {
            hoverEntity = null;
            hoverStack = List.of();
            EditorShortcuts.releaseMovement();
            EditorShortcuts.sync(client);
            syncTyped(client);
            return;
        }

        resolveSelection(client, player);
        if (!active) return;

        // H: 상세 도움말 토글
        if (EditorShortcuts.helpPressed(client)) showHelp = !showHelp;

        // 에디터 모드에서는 클릭이 바닐라 동작(공격/설치/아이템 사용)으로 가지 않게 전부 소비한다.
        // (블록 상호작용 자체도 DisplayEditClient 의 Fabric 콜백이 따로 막는다)
        boolean attackPressed = false;
        boolean usePressed = false;
        while (client.options.keyAttack.consumeClick()) attackPressed = true;
        while (client.options.keyUse.consumeClick()) usePressed = true;
        while (client.options.keyPickItem.consumeClick()) { /* 가운데 클릭 무시 */ }
        // 친구 창(기본 O)은 에디터 모드에서 열지 않는다. Ctrl+O(템플릿 라이브러리)와 같은 키라서 함께 열리던 문제.
        // START_CLIENT_TICK 은 바닐라 입력 처리보다 먼저라서 여기서 눌림을 소비하면 바닐라가 열지 못한다.
        // 26.4: Options#keySocialInteractions 가 keyOtherPlayers 로 이름이 바뀌었다.
        while (client.options.keyOtherPlayers.consumeClick()) { /* 눌림 소비 */ }
        if (DisplayEditClient.MULTI_SELECT != null) {
            while (DisplayEditClient.MULTI_SELECT.consumeClick()) { /* 눌림 횟수만 비운다. 상태는 isDown 으로 본다 */ }
        }

        KeyMapping[] slots = client.options.keyHotbarSlots;
        for (int i = 0; i < slots.length; i++) {
            while (slots[i].consumeClick()) {
                if (i < Mode.values().length && drag == null) mode = Mode.values()[i];
            }
        }
        boolean attackHeld = client.options.keyAttack.isDown();

        hoverEntity = hovered;
        hoverStack = hovered == null ? List.of() : stack;

        // 편집 단축키 (Ctrl+Z/Y/X/C/V/D/A/G, Delete). 드래그 중에는 처리하지 않고 눌림 상태만 맞춘다
        if (drag == null) EditorShortcuts.poll(client);
        else EditorShortcuts.sync(client);

        // 다중 선택 키(기본 왼쪽 Ctrl): 누른 채 클릭하면 선택에 추가/제거. 물리 Ctrl 도 항상 된다
        // (키 설정이 같은 키를 쓰는 다른 동작과 겹쳐 isDown 이 안 올 수 있어서)
        boolean ctrl = EditorShortcuts.ctrlDown(client);
        EditorShortcuts.suppressMovement(client, ctrl); // 다중 선택 키를 누르는 동안 WASD/점프/웅크리기/달리기 무시
        if (pose == null) {
            // 선택된 엔티티가 없거나 아직 클라이언트에 나타나지 않음. 바라보는 디스플레이는 고르거나 열 수 있다
            if (hovered != null && attackPressed) {
                if (ctrl) toggle(hovered);
                else selectOrCycle(hovered, stack);
            } else if (hovered != null && usePressed) {
                openFor(client, hovered);
            }
            return;
        }

        GizmoView v = GizmoView.of(client, player, 1.0f);

        if (drag != null) {
            snapOn = ctrl;                                   // 다중 선택 키를 누르는 동안 스냅
            snapFine = ctrl && EditorShortcuts.shiftDown(client); // + Shift = 세밀 스냅
            int typed = pollTyping(client, drag);            // 0: 없음, 1: 수치가 바뀜, 2: Enter
            if (usePressed) {
                cancelDrag();                 // 드래그 중 우클릭 = 취소
            } else {
                // 수치를 막 입력했거나, F1 로 HUD 를 숨기는 등 render 가 안 불린 경우 틱에서 갱신
                if (typed != 0 || !renderedSinceTick) updateDrag(client, v);
                // 수치를 입력 중이면 마우스를 놓아도 끝나지 않고 Enter 로 확정한다
                if (drag != null && (typed == 2 || (!attackHeld && !drag.typing && !drag.sticky))) finishDrag(client);
            }
            renderedSinceTick = false;
            return;
        }

        if (holdRefresh > 0) {
            holdRefresh--;
        } else if (++syncTick >= syncInterval()) {
            syncTick = 0;
            refresh();
        }

        hoverPart = pickPart(v);
        // 핸들에 십자선을 맞추고 Enter: 마우스를 누르지 않고 수치를 직접 입력하는 모드를 시작한다
        if (pollEnterStart(client) && hoverPart != null) {
            beginDrag(client, v);
            if (drag != null) {
                drag.sticky = true;
                updateDrag(client, v);
            }
            return;
        }
        if (attackPressed && attackHeld) {
            // 핸들이 우선이다. Ctrl 을 미리 눌러 둔 채로 잡아도 드래그가 시작되어 스냅이 바로 적용된다.
            // 예외: Ctrl + 아직 선택 안 된 디스플레이 위의 가운데 핸들은 예전처럼 선택에 추가한다.
            boolean addToSelection = ctrl && hoverPart == Part.CENTER && hovered != null
                    && !selIds.contains(hovered.getUUID());
            if (hoverPart != null && !addToSelection) {
                beginDrag(client, v);
            } else if (ctrl && hovered != null) {
                toggle(hovered);                  // Ctrl + 클릭: 선택에 추가/제거
            } else if (hovered != null) {
                selectOrCycle(hovered, stack);    // 겹쳐 있고 이미 고른 것이면 다음 것으로
            }
        } else if (usePressed) {
            // 우클릭 -> 편집 UI. (G 키와 같은 용도)
            //  - 디스플레이를 바라보고 있으면 그것(이미 선택된 것이면 선택 전체)의 편집 UI + 파트 목록
            //  - 선택한 디스플레이의 핸들에 십자선이 걸려 있어도(엔티티를 바라보면 보통 핸들과 겹친다) 대표 디스플레이를 연다
            if (hovered != null) {
                openFor(client, hovered);
            } else if (hoverPart != null && selected != null) {
                DisplayEditClient.openEditorScreen(client, selected);
            }
        }
    }

    /**
     * 선택된 엔티티들을 UUID 로 찾아 members 를 맞춘다.
     * 없어졌거나 아직 안 나타난 것은 잠시(3초) 다시 찾아보고, 끝내 못 찾으면(삭제/kill 등) 선택에서만 뺀다.
     * 에디터 모드는 유지한다. 선택이 없는 동안에는 다른 디스플레이를 클릭해서 고르거나 G 로 새로 만들 수 있다.
     */
    private static void resolveSelection(Minecraft client, Player player) {
        if (selIds.isEmpty()) {
            if (!members.isEmpty() || selected != null || pose != null) clearResolved();
            return;
        }
        boolean valid = members.size() == selIds.size();
        if (valid) {
            for (Display m : members) {
                if (m.isRemoved()) {
                    valid = false;
                    break;
                }
            }
        }
        if (valid) {
            missingTicks = 0;
            return;
        }

        final Set<UUID> ids = new HashSet<>(selIds);
        List<Display> found = client.level.getEntitiesOfClass(
                Display.class, player.getBoundingBox().inflate(64.0), d -> ids.contains(d.getUUID()));
        List<Display> ordered = new ArrayList<>();
        for (UUID id : selIds) {
            for (Display d : found) {
                if (d.getUUID().equals(id)) {
                    ordered.add(d);
                    break;
                }
            }
        }

        boolean changed = ordered.size() != members.size();
        if (!changed) {
            for (int i = 0; i < ordered.size(); i++) {
                if (ordered.get(i) != members.get(i)) {
                    changed = true;
                    break;
                }
            }
        }
        if (ordered.size() == selIds.size()) {
            missingTicks = 0;
        } else if (++missingTicks > 60) {
            Set<UUID> have = new HashSet<>();
            for (Display d : ordered) have.add(d.getUUID());
            selIds.retainAll(have);
            if (selectedId == null || !selIds.contains(selectedId)) {
                selectedId = selIds.isEmpty() ? null : selIds.iterator().next();
            }
            missingTicks = 0;
            changed = true;
        }

        if (changed || selected == null) {
            drag = null;
            previewed = null;
            memberStart = null;
            memberPreviewed = null;
            dragBefore = null;
            hoverPart = null;
            members.clear();
            members.addAll(ordered);
            rebuildFrame();
        }
    }

    private static void clearResolved() {
        members.clear();
        selected = null;
        pose = null;
        drag = null;
        previewed = null;
        memberStart = null;
        memberPreviewed = null;
        dragBefore = null;
        hoverPart = null;
    }

    // ------------------------------------------------------------------
    // 포즈 (위치 / 방향 / transformation)
    // ------------------------------------------------------------------

    private static final class Pose {
        Vec3 pos = Vec3.ZERO;
        float yaw;
        float pitch;
        final Vector3f translation = new Vector3f();
        final Vector3f scale = new Vector3f(1f, 1f, 1f);
        final Quaternionf left = new Quaternionf();
        final Quaternionf right = new Quaternionf();

        Pose copy() {
            Pose c = new Pose();
            c.pos = pos;
            c.yaw = yaw;
            c.pitch = pitch;
            c.translation.set(translation);
            c.scale.set(scale);
            c.left.set(left);
            c.right.set(right);
            return c;
        }

        /** 엔티티 자체의 방향. (바닐라 fixed 빌보드와 같은 식. 보통 yaw/pitch 가 0 이라 항등) */
        Quaternionf orientation() {
            return new Quaternionf().rotationYXZ(-yaw * DEG, pitch * DEG, 0f);
        }

        boolean sameAs(Pose o) {
            return pos.equals(o.pos) && translation.equals(o.translation) && scale.equals(o.scale)
                    && left.equals(o.left) && right.equals(o.right);
        }
    }

    private static double num(ListTag list, int i, double fallback) {
        return i < list.size() && list.get(i) instanceof NumericTag n ? n.doubleValue() : fallback;
    }

    private static Pose readPose(CompoundTag nbt) {
        Pose p = new Pose();
        ListTag pos = nbt.getListOrEmpty("Pos");
        p.pos = new Vec3(num(pos, 0, 0), num(pos, 1, 0), num(pos, 2, 0));
        ListTag rot = nbt.getListOrEmpty("Rotation");
        p.yaw = (float) num(rot, 0, 0);
        p.pitch = (float) num(rot, 1, 0);

        CompoundTag t = nbt.getCompoundOrEmpty("transformation");
        ListTag tr = t.getListOrEmpty("translation");
        p.translation.set((float) num(tr, 0, 0), (float) num(tr, 1, 0), (float) num(tr, 2, 0));
        ListTag sc = t.getListOrEmpty("scale");
        p.scale.set((float) num(sc, 0, 1), (float) num(sc, 1, 1), (float) num(sc, 2, 1));
        readQuat(t.getListOrEmpty("left_rotation"), p.left);
        readQuat(t.getListOrEmpty("right_rotation"), p.right);
        return p;
    }

    private static void readQuat(ListTag list, Quaternionf out) {
        if (list.size() == 4) {
            out.set((float) num(list, 0, 0), (float) num(list, 1, 0), (float) num(list, 2, 0), (float) num(list, 3, 1));
            if (out.lengthSquared() > 1e-8f) out.normalize();
            else out.identity();
        } else {
            out.identity(); // {axis, angle} 같은 입력용 형식은 저장된 NBT 에 나오지 않는다
        }
    }

    private static ListTag floats(float... values) {
        ListTag list = new ListTag();
        for (float v : values) list.add(FloatTag.valueOf(v));
        return list;
    }

    private static CompoundTag transformationTag(Pose p) {
        CompoundTag t = new CompoundTag();
        t.put("left_rotation", floats(p.left.x, p.left.y, p.left.z, p.left.w));
        t.put("right_rotation", floats(p.right.x, p.right.y, p.right.z, p.right.w));
        t.put("translation", floats(p.translation.x, p.translation.y, p.translation.z));
        t.put("scale", floats(p.scale.x, p.scale.y, p.scale.z));
        return t;
    }

    private static boolean isBlock() {
        return !isMulti() && selected instanceof Display.BlockDisplay;
    }

    /**
     * 기즈모가 놓이는 곳(월드 좌표).
     * block_display 는 블록의 중심(엔티티 위치가 모서리라서), 그 외에는 엔티티 위치(+translation).
     */
    private static Vec3 pivot(Pose p) {
        return pivotOf(isBlock(), p);
    }

    private static Vec3 pivotOf(boolean block, Pose p) {
        Vector3f local = new Vector3f(p.translation);
        if (block) {
            local.add(p.left.transform(new Vector3f(p.scale).mul(0.5f), new Vector3f()));
        }
        Vector3f w = p.orientation().transform(local, new Vector3f());
        return p.pos.add(w.x, w.y, w.z);
    }

    /** 회전/크기 뒤에도 block_display 의 중심이 제자리에 있도록 translation 을 보정한다. */
    private static void keepPivot(Pose next, Pose start) {
        if (!isBlock()) return;
        Vector3f p0 = start.left.transform(new Vector3f(start.scale).mul(0.5f), new Vector3f());
        Vector3f p1 = next.left.transform(new Vector3f(next.scale).mul(0.5f), new Vector3f());
        next.translation.set(start.translation).add(p0).sub(p1);
    }

    /**
     * 모드별 축 방향(월드, 단위벡터). 이동: 월드 축 / 회전: 엔티티 축 / 크기: 엔티티 × left_rotation 축.
     * altSpace 가 켜져 있으면 이동은 엔티티 × left_rotation 축(로컬), 회전은 월드 축이 된다.
     */
    private static Vec3 axisWorld(Mode m, int i, Pose p) {
        Vector3f e = new Vector3f(i == 0 ? 1f : 0f, i == 1 ? 1f : 0f, i == 2 ? 1f : 0f);
        Vector3f out = new Vector3f(e);
        switch (m) {
            case ROTATE -> {
                if (!altSpace) p.orientation().transform(e, out);
            }
            case SCALE -> new Quaternionf(p.orientation()).mul(p.left).transform(e, out);
            case MOVE -> {
                if (altSpace) new Quaternionf(p.orientation()).mul(p.left).transform(e, out);
            }
        }
        return new Vec3(out.x, out.y, out.z).normalize();
    }

    // ------------------------------------------------------------------
    // 시선 / 투영
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 핸들 선택
    // ------------------------------------------------------------------

    /** 축마다 마지막으로 쓴 팔 방향. 시선과 거의 수직일 때 방향이 깜빡이며 뒤집히지 않게 이전 값을 유지하는 데 쓴다. */
    private static final double[] lastArmSign = {1.0, 1.0, 1.0};

    /**
     * 이동/크기 모드에서 축마다 팔(핸들)을 뻗는 방향(+1 / -1).
     * 팔은 항상 보는 사람 쪽으로 뻗는다. 축의 +방향이 시선 반대쪽(엔티티 뒤쪽)을 향하면 반대로 뒤집어서,
     * 핸들이 엔티티 뒤로 숨거나 바닥 속으로 파묻히지 않게 한다. (드래그 중에는 잡을 때의 방향을 유지한다)
     * 회전 모드의 고리는 영향이 없다.
     */
    private static double[] armSigns(GizmoView v, Vec3 o) {
        if (drag != null) return drag.armSign;
        double[] out = {1.0, 1.0, 1.0};
        if (pose == null || mode == Mode.ROTATE) return out;
        Vec3 toEye = v.eye().subtract(o);
        double d = Math.max(1e-6, toEye.length());
        for (int i = 0; i < 3; i++) {
            double c = axisWorld(mode, i, pose).dot(toEye) / d;
            if (c > 0.08) lastArmSign[i] = 1.0;
            else if (c < -0.08) lastArmSign[i] = -1.0;
            out[i] = lastArmSign[i];
        }
        return out;
    }

    private static Part pickPart(GizmoView v) {
        if (pose == null) return null;
        Vec3 o = pivot(pose);
        double dist = Math.max(0.5, v.eye().distanceTo(o));
        double len = dist * ARM;
        double[] sign = armSigns(v, o);

        double best = Double.MAX_VALUE;
        Part bestPart = null;

        if (mode != Mode.ROTATE) {
            double dc = rayPointDistance(v, o);
            if (dc < dist * 0.035) {
                best = 0; // 가운데 핸들 우선
                bestPart = Part.CENTER;
            }
        }
        if (bestPart != null) return bestPart;

        for (int i = 0; i < 3; i++) {
            Vec3 a = axisWorld(mode, i, pose);
            if (mode == Mode.ROTATE) {
                Vec3 hit = rayPlane(v, o, a);
                if (hit == null) continue;
                double err = Math.abs(hit.subtract(o).length() - len * 0.9);
                if (err < dist * 0.035 && err / dist < best) {
                    best = err / dist;
                    bestPart = Part.values()[i];
                }
            } else {
                Vec3 arm = a.scale(sign[i]); // 보는 사람 쪽으로 뻗은 팔
                double t = lineParam(v, o, arm);
                if (Double.isNaN(t)) t = 0; // 평행이면 시작점 기준
                t = clamp(t, len * 0.15, len);
                double d = rayPointDistance(v, o.add(arm.scale(t)));
                if (d < dist * 0.025 && d / dist < best) {
                    best = d / dist;
                    bestPart = Part.values()[i];
                }
            }
        }
        return bestPart;
    }

    // ------------------------------------------------------------------
    // 드래그
    // ------------------------------------------------------------------

    private static final class Drag {
        Part part;
        Mode mode;
        Pose start;
        Vec3 pivot;
        Vec3 axis = Vec3.ZERO;
        Vector3f localAxis = new Vector3f();
        Vec3 normal = Vec3.ZERO;
        Vec3 grab = Vec3.ZERO;
        double t0;
        double lastAngle;
        double total;
        float pitch0;
        double arm;
        /** 잡을 때의 팔 방향(축마다 +1 / -1). 드래그 중에는 시점이 바뀌어도 뒤집지 않는다. */
        double[] armSign = {1.0, 1.0, 1.0};
        String readout = "";
        /** 키보드로 입력 중인 수치. 비어 있지 않으면(typing) 마우스 대신 이 값을 쓴다. */
        final StringBuilder[] typed = {new StringBuilder(), new StringBuilder(), new StringBuilder()};
        /** 지금 입력 중인 칸 (0=x, 1=y, 2=z). 방향키/Tab 으로 바꾼다. */
        int field;
        boolean typing;
        /** Enter 로 시작한 키보드 입력 모드. 마우스를 누르고 있지 않아도 Enter(확정) / 우클릭(취소) 전까지 유지된다. */
        boolean sticky;
    }

    private static void beginDrag(Minecraft client, GizmoView v) {
        Part part = hoverPart;
        if (part == null || pose == null) return;

        Drag d = new Drag();
        d.part = part;
        d.mode = mode;
        d.start = pose.copy();
        d.pivot = pivot(pose);
        d.arm = Math.max(0.5, v.eye().distanceTo(d.pivot)) * ARM;
        d.armSign = armSigns(v, d.pivot); // drag 는 아직 null 이라 지금 시점으로 계산된다
        if (part != Part.CENTER) {
            int i = part.ordinal();
            d.axis = axisWorld(mode, i, pose);
            d.localAxis = new Vector3f(i == 0 ? 1f : 0f, i == 1 ? 1f : 0f, i == 2 ? 1f : 0f);
            if (mode == Mode.ROTATE && altSpace) {
                // 월드 축을 엔티티 기준으로 옮긴다. (left_rotation 은 엔티티 방향 안쪽에서 적용된다)
                pose.orientation().conjugate(new Quaternionf()).transform(d.localAxis, d.localAxis);
            }
        }

        switch (mode) {
            case MOVE -> {
                if (part == Part.CENTER) {
                    d.normal = v.dir();
                    Vec3 hit = rayPlane(v, d.pivot, d.normal);
                    if (hit == null) return;
                    d.grab = hit;
                } else {
                    double t = lineParam(v, d.pivot, d.axis);
                    if (Double.isNaN(t)) return;
                    d.t0 = t;
                }
            }
            case ROTATE -> {
                Vec3 hit = rayPlane(v, d.pivot, d.axis);
                if (hit == null) return;
                d.lastAngle = angleOf(hit.subtract(d.pivot), d.axis);
            }
            case SCALE -> {
                if (part == Part.CENTER) {
                    d.pitch0 = client.player.getXRot();
                } else {
                    double t = lineParam(v, d.pivot, d.axis);
                    if (Double.isNaN(t)) return;
                    double min = d.arm * 0.3; // 피벗 근처를 잡아도 배율이 폭주하지 않게
                    d.t0 = Math.abs(t) < min ? (t < 0 ? -min : min) : t;
                }
            }
        }
        d.field = part == Part.CENTER ? 0 : part.ordinal(); // 잡은 축의 칸부터 입력
        syncTyped(client); // 드래그 시작 전에 눌려 있던 키가 입력으로 처리되지 않게
        drag = d;
        previewed = d.start.copy();
        if (isMulti()) {
            // 다중 선택: 각 멤버의 시작 포즈를 기억해 둔다
            memberStart = new Pose[members.size()];
            memberPreviewed = new Pose[members.size()];
            for (int i = 0; i < members.size(); i++) {
                memberStart[i] = readPose(EntityNbt.save(members.get(i)));
                memberPreviewed[i] = memberStart[i].copy();
            }
        }
        // 되돌리기 기록용: 드래그 시작 시점의 모습
        dragBefore = new ArrayList<>();
        if (isMulti()) {
            for (Display m : members) dragBefore.add(EntitySnapshot.of(m));
        } else {
            dragBefore.add(EntitySnapshot.of(selected));
        }
    }

    /** 시선에 맞춰 새 포즈를 계산하고 미리보기에 적용한다. (프레임마다 불린다) */
    private static void updateDrag(Minecraft client, GizmoView v) {
        Drag d = drag;
        if (d == null || selected == null || pose == null) return;
        boolean multi = isMulti();
        Pose next = d.start.copy();

        boolean kb = d.typing || d.sticky; // 키보드로 입력 중이면 마우스는 무시한다
        double step = snapStep(d.mode);

        switch (d.mode) {
            case MOVE -> {
                Vec3 delta;
                if (kb) {
                    // x, y, z 를 축 기준 이동량(칸)으로 직접 입력. (기본은 월드 축, 축 기준 전환이 켜지면 로컬 축)
                    double mx = clamp(typedAt(d, 0, 0.0), -256.0, 256.0);
                    double my = clamp(typedAt(d, 1, 0.0), -256.0, 256.0);
                    double mz = clamp(typedAt(d, 2, 0.0), -256.0, 256.0);
                    if (altSpace) {
                        delta = axisWorld(Mode.MOVE, 0, d.start).scale(mx)
                                .add(axisWorld(Mode.MOVE, 1, d.start).scale(my))
                                .add(axisWorld(Mode.MOVE, 2, d.start).scale(mz));
                    } else {
                        delta = new Vec3(mx, my, mz);
                    }
                } else if (d.part == Part.CENTER) {
                    Vec3 hit = rayPlane(v, d.pivot, d.normal);
                    if (hit == null) return;
                    delta = hit.subtract(d.grab);
                    if (snapOn) delta = new Vec3(snap(delta.x, step), snap(delta.y, step), snap(delta.z, step));
                } else {
                    double t = lineParam(v, d.pivot, d.axis);
                    if (Double.isNaN(t)) return;
                    double dist = clamp(t - d.t0, -256.0, 256.0);
                    if (snapOn) dist = snap(dist, step);
                    delta = d.axis.scale(dist);
                }
                Vec3 np = d.start.pos.add(delta);
                next.pos = np;
                Vec3 moved = np.subtract(d.start.pos);
                d.readout = String.format(Locale.ROOT, "Δ %.2f  %.2f  %.2f", moved.x, moved.y, moved.z);
            }
            case ROTATE -> {
                Vec3 hit = rayPlane(v, d.pivot, d.axis);
                if (hit != null) {
                    // 입력 중에도 누적 각도는 계속 따라가 둔다 (지우면 마우스 값으로 자연스럽게 돌아간다)
                    double ang = angleOf(hit.subtract(d.pivot), d.axis);
                    d.total += wrap(ang - d.lastAngle);
                    d.lastAngle = ang;
                } else if (!kb) {
                    return;
                }
                Quaternionf delta;
                if (kb) {
                    // x, y, z 를 엔티티 축 기준 회전각(도)으로 직접 입력
                    double rx = typedAt(d, 0, 0.0), ry = typedAt(d, 1, 0.0), rz = typedAt(d, 2, 0.0);
                    delta = new Quaternionf().rotationXYZ((float) Math.toRadians(rx), (float) Math.toRadians(ry), (float) Math.toRadians(rz));
                    if (altSpace) {
                        // 월드 축 기준으로 입력한 회전을 엔티티 기준으로 옮긴다: O^-1 · R · O
                        Quaternionf o = d.start.orientation();
                        delta = o.conjugate(new Quaternionf()).mul(delta).mul(o);
                    }
                    d.readout = String.format(Locale.ROOT, "%.1f°  %.1f°  %.1f°", rx, ry, rz);
                } else {
                    double a = d.total;
                    if (snapOn) a = Math.toRadians(snap(Math.toDegrees(a), step));
                    delta = new Quaternionf().rotationAxis((float) a, d.localAxis.x, d.localAxis.y, d.localAxis.z);
                    d.readout = String.format(Locale.ROOT, "%.1f°", Math.toDegrees(a));
                }
                delta.mul(d.start.left, next.left).normalize();
                keepPivot(next, d.start);
            }
            case SCALE -> {
                double[] fs = {1.0, 1.0, 1.0};
                if (kb) {
                    // x, y, z 를 축별 배율로 직접 입력 (다중 선택은 균등 배율만 가능해서 x 값을 모두에 쓴다)
                    for (int i = 0; i < 3; i++) fs[i] = typedAt(d, i, 1.0);
                    if (multi) fs[1] = fs[2] = fs[0];
                } else {
                    double f;
                    if (d.part == Part.CENTER) {
                        // 시선을 위로 올리면 커지고 내리면 작아진다
                        f = Math.exp(-(client.player.getXRot() - d.pitch0) * 0.03);
                    } else {
                        double t = lineParam(v, d.pivot, d.axis);
                        if (Double.isNaN(t)) return;
                        f = t / d.t0;
                    }
                    if (snapOn) {
                        f = snap(f, step);
                        if (f <= 0) f = step;
                    }
                    fs[0] = fs[1] = fs[2] = f;
                }
                for (int i = 0; i < 3; i++) fs[i] = clamp(fs[i], 0.01, 100.0);
                for (int i = 0; i < 3; i++) {
                    // 마우스 조작: 다중 선택은 어느 핸들이든 균등 배율, 단일 선택은 잡은 축만
                    if (!kb && !multi && d.part != Part.CENTER && d.part.ordinal() != i) continue;
                    float s = d.start.scale.get(i);
                    double value = Math.abs(s) * fs[i];
                    next.scale.setComponent(i, (float) (Math.signum(s == 0f ? 1f : s) * value));
                }
                keepPivot(next, d.start);
                d.readout = kb
                        ? String.format(Locale.ROOT, "×%.2f  ×%.2f  ×%.2f", fs[0], fs[1], fs[2])
                        : String.format(Locale.ROOT, "×%.2f", fs[0]);
            }
        }
        if (snapOn && !kb) {
            d.readout += String.format(Locale.ROOT, "  [snap %s]", step == Math.rint(step) ? Integer.toString((int) step) : Double.toString(step));
        }

        if (!next.sameAs(pose)) {
            pose = next;
            applyPreview(next);
        }
    }

    // ---- 스냅 / 수치 입력 ----

    private static double snapStep(Mode m) {
        return switch (m) {
            case MOVE -> snapFine ? DeeSettings.snapMoveFine : DeeSettings.snapMove;
            case ROTATE -> snapFine ? DeeSettings.snapRotFine : DeeSettings.snapRot;
            case SCALE -> snapFine ? DeeSettings.snapScaleFine : DeeSettings.snapScale;
        };
    }

    /** i 번째 칸(0=x, 1=y, 2=z)에 입력한 수치. 비었거나 "-" 처럼 아직 숫자가 아니면 fallback. */
    private static double typedAt(Drag d, int i, double fallback) {
        try {
            return Double.parseDouble(d.typed[i].toString());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** TYPE_KEYS 의 i 번째 키가 뜻하는 문자. 숫자/'.'/'-', Backspace 는 '\b', Enter 는 '\n'. */
    private static char typeChar(int i) {
        if (i == 27) return '<';  // 왼쪽 방향키: 이전 칸
        if (i == 28) return '>';  // 오른쪽 방향키: 다음 칸
        if (i == 29) return '\t'; // Tab: 다음 칸
        if (i < 10) return (char) ('0' + i);
        if (i == 10 || i == 24) return '.';
        if (i == 11 || i == 25) return '-';
        if (i == 12) return '\b';
        if (i == 13 || i == 26) return '\n';
        return (char) ('0' + (i - 14)); // 키패드 숫자
    }

    /** 지금 눌려 있는 키를 "이미 눌려 있음"으로 기록한다. (새로 눌린 순간만 입력으로 보기 위해) */
    private static void syncTyped(Minecraft client) {
        for (int i = 0; i < TYPE_KEYS.length; i++) typedHeld[i] = typeDown(client, i);
    }

    /** 드래그 중이 아닐 때: Enter 가 새로 눌렸는지. (눌림 상태도 함께 갱신한다) */
    private static boolean pollEnterStart(Minecraft client) {
        boolean enter = false;
        for (int i = 0; i < TYPE_KEYS.length; i++) {
            boolean now = typeDown(client, i);
            if (now && !typedHeld[i] && typeChar(i) == '\n') enter = true;
            typedHeld[i] = now;
        }
        return enter;
    }

    /** 드래그 중 새로 눌린 숫자 키를 입력에 반영한다. 0: 변화 없음, 1: 수치가 바뀜, 2: Enter(확정). */
    private static int pollTyping(Minecraft client, Drag d) {
        int result = 0;
        for (int i = 0; i < TYPE_KEYS.length; i++) {
            boolean now = typeDown(client, i);
            boolean fresh = now && !typedHeld[i];
            typedHeld[i] = now;
            if (!fresh) continue;
            char c = typeChar(i);
            if (c == '\n') {
                result = 2;
            } else if (c == '<' || c == '>' || c == '\t') {
                d.field = (d.field + (c == '<' ? 2 : 1)) % 3; // 왼쪽: 이전 칸 / 오른쪽, Tab: 다음 칸
                if (result == 0) result = 1;
            } else {
                StringBuilder b = d.typed[d.field];
                if (c == '\b') {
                    if (b.length() > 0) {
                        b.setLength(b.length() - 1);
                        if (result == 0) result = 1;
                    }
                } else if (b.length() < 10) {
                    boolean ok = c == '-' ? b.length() == 0
                            : c == '.' ? b.indexOf(".") < 0
                              : true;
                    if (ok) {
                        b.append(c);
                        if (result == 0) result = 1;
                    }
                }
            }
        }
        d.typing = d.typed[0].length() > 0 || d.typed[1].length() > 0 || d.typed[2].length() > 0;
        return result;
    }

    private static void cancelDrag() {
        if (drag == null) return;
        if (isMulti() && memberStart != null) {
            restoreMembers();
            drag = null;
            previewed = null;
            memberStart = null;
            memberPreviewed = null;
            dragBefore = null;
            rebuildFrame();
            return;
        }
        pose = drag.start;
        applyPreview(pose);
        previewed = null;
        dragBefore = null;
        drag = null;
    }

    private static void finishDrag(Minecraft client) {
        Drag d = drag;
        List<EntitySnapshot> before = dragBefore;
        drag = null;
        previewed = null;
        dragBefore = null;
        if (d == null || selected == null || pose == null) {
            memberStart = null;
            memberPreviewed = null;
            return;
        }
        Component label = Component.translatable("dee.gizmo.mode." + d.mode.name().toLowerCase(Locale.ROOT));

        if (isMulti() && memberStart != null) {
            List<EntitySnapshot> after = new ArrayList<>();
            boolean changed = false;
            for (int i = 0; i < members.size() && i < memberStart.length; i++) {
                Pose np = transformMember(memberStart[i], d.start, pose);
                List<String> commands = commandsFor(members.get(i).getStringUUID(), memberStart[i], np);
                outbox.addAll(commands);
                if (!commands.isEmpty()) changed = true;
                if (before != null && i < before.size()) after.add(before.get(i).with(np.pos, transformationTag(np)));
            }
            if (changed && before != null && after.size() == before.size()) {
                EditorOps.recordTransform(label, before, after);
            }
            memberStart = null;
            memberPreviewed = null;
            rebuildFrame();   // 기즈모를 새 중심으로 다시 놓는다 (회전/크기 값은 항등으로 초기화)
            holdRefresh = 10 + outbox.size() / DeeSettings.outboxPerTick;
            return;
        }

        List<String> commands = commandsFor(selected.getStringUUID(), d.start, pose);
        outbox.addAll(commands);
        if (!commands.isEmpty() && before != null && before.size() == 1) {
            EditorOps.recordTransform(label, before, List.of(before.get(0).with(pose.pos, transformationTag(pose))));
        }
        holdRefresh = 10 + outbox.size() / DeeSettings.outboxPerTick;
    }

    private static boolean sameTransform(Pose a, Pose b) {
        return a.translation.equals(b.translation) && a.scale.equals(b.scale)
                && a.left.equals(b.left) && a.right.equals(b.right);
    }

    /**
     * (text_display 전용) transformation 만 클라이언트 엔티티의 동기화 데이터에 직접 넣는다. (NBT 를 save/load 하지 않는다)
     * NBT 를 통째로 다시 load 하면 text 값이 비어 버리기 때문이다.
     * Display.setTransformation 은 Fabric 의 transitive access widener 로 접근할 수 있다. (26.3 기준 확인)
     */
    private static boolean applyTransformation(Display e, Pose p) {
        e.setTransformation(new Transformation(
                new Vector3f(p.translation), new Quaternionf(p.left),
                new Vector3f(p.scale), new Quaternionf(p.right)));
        return true;
    }

    /**
     * 한 엔티티에 미리보기를 적용한다. (클라이언트 엔티티에만 적용되고, 서버에는 마우스를 놓을 때 명령으로 간다)
     * - 위치: setPos
     * - 회전/크기 (transformation 이 바뀐 경우에만):
     *   · text_display: transformation 만 직접 설정. (NBT 를 다시 load 하면 text 가 비어 버린다)
     *   · block_display / item_display: 현재 NBT 를 읽어 transformation 만 바꿔서 다시 load
     *     (fast 이면 NBT 를 거치지 않고 text_display 와 같은 직접 설정을 먼저 시도한다. 여러 개를 한꺼번에 움직일 때 쓴다)
     * last 는 마지막으로 반영한 포즈(null 이면 transformation 은 건너뜀). 반영한 포즈를 돌려준다.
     */
    private static Pose previewEntity(Display e, Pose p, Pose last, boolean fast) {
        Pose now = last;
        if (LIVE_TRANSFORM_PREVIEW && last != null && !sameTransform(p, last)) {
            boolean text = e instanceof Display.TextDisplay;
            boolean done = false;
            if (text || fast) done = applyTransformation(e, p);
            if (!done && !text) {
                try {
                    CompoundTag nbt = EntityNbt.save(e);
                    nbt.put("transformation", transformationTag(p));
                    EntityNbt.load(e, nbt);
                    done = true;
                } catch (RuntimeException ignored) {
                    // 미리보기가 실패해도 기즈모와 수치 표시, 확정 시 적용은 그대로 동작한다
                }
            }
            if (done) now = p.copy();
        }
        e.setPos(p.pos.x, p.pos.y, p.pos.z);
        return now;
    }

    private static void applyPreview(Pose p) {
        editEpoch++;
        if (selected == null) return;
        if (isMulti()) {
            previewMulti(p);
            return;
        }
        previewed = previewEntity(selected, p, previewed, false);
    }

    /** 다중 선택: 기즈모(기준 포즈)의 변화를 모든 멤버에 같은 식으로 적용해 미리보기. */
    private static void previewMulti(Pose next) {
        if (drag == null || memberStart == null || memberPreviewed == null) return;
        for (int i = 0; i < members.size() && i < memberStart.length; i++) {
            Pose np = transformMember(memberStart[i], drag.start, next);
            memberPreviewed[i] = previewEntity(members.get(i), np, memberPreviewed[i], true);
        }
    }

    private static void restoreMembers() {
        if (memberStart == null || memberPreviewed == null) return;
        for (int i = 0; i < members.size() && i < memberStart.length; i++) {
            memberPreviewed[i] = previewEntity(members.get(i), memberStart[i], memberPreviewed[i], true);
        }
    }

    /**
     * 기준 포즈가 f0 -> f1 으로 바뀔 때(이동 + 회전 q + 균등 배율 f, 회전/배율의 중심은 f0.pos) 멤버 s 의 새 포즈.
     * 멤버의 월드 변환 M = T(pos)·O·T(translation)·L·S·R 에 그룹 변환을 곱해 같은 형태로 다시 쓴 것이다.
     *   pos' = 중심' + f·q·(pos - 중심),  translation' = f·(O⁻¹qO)·translation,  left' = (O⁻¹qO)·left,  scale' = f·scale
     * (O = 엔티티 자체의 방향. 회전 q 는 월드 기준)
     */
    private static Pose transformMember(Pose s, Pose f0, Pose f1) {
        Pose n = s.copy();
        Quaternionf q = new Quaternionf(f1.left).mul(new Quaternionf(f0.left).conjugate());
        boolean rotated = !(q.x == 0f && q.y == 0f && q.z == 0f && q.w == 1f);
        float f = f0.scale.x == 0f ? 1f : f1.scale.x / f0.scale.x;
        Vec3 move = f1.pos.subtract(f0.pos);

        if (!rotated && f == 1f) {
            n.pos = s.pos.add(move);   // 순수 이동: 값이 미세하게 달라지지 않도록 그대로 더한다
            return n;
        }

        Vec3 rel = s.pos.subtract(f0.pos);
        Vector3f r = q.transform(new Vector3f((float) rel.x, (float) rel.y, (float) rel.z), new Vector3f());
        n.pos = f0.pos.add(move).add(r.x * f, r.y * f, r.z * f);

        Vector3f t = new Vector3f(s.translation);
        if (rotated) {
            Quaternionf o = s.orientation();
            Quaternionf qp = new Quaternionf(o).invert().mul(q).mul(o);
            t = qp.transform(new Vector3f(s.translation), new Vector3f());
            n.left.set(new Quaternionf(qp).mul(s.left).normalize());
        }
        n.translation.set(t).mul(f);
        n.scale.set(s.scale).mul(f);
        return n;
    }

    /** 바뀐 것만 명령으로 보낸다: 위치 -> tp, 회전/크기 -> data merge entity (transformation). */
    private static List<String> commandsFor(String id, Pose from, Pose to) {
        List<String> out = new ArrayList<>(2);
        if (!to.pos.equals(from.pos)) {
            out.add(String.format(Locale.ROOT, "tp %s %.5f %.5f %.5f", id, to.pos.x, to.pos.y, to.pos.z));
        }
        boolean transformChanged = !to.translation.equals(from.translation) || !to.scale.equals(from.scale)
                || !to.left.equals(from.left) || !to.right.equals(from.right);
        if (transformChanged) {
            out.add("data merge entity " + id + " {transformation:" + transformationTag(to) + "}");
        }
        return out;
    }

    // ------------------------------------------------------------------
    // HUD 렌더링 (DisplayEditClient 가 HudElementRegistry 로 연결)
    // ------------------------------------------------------------------

    static void render(Minecraft client, GuiGraphicsExtractor g, float partial) {
        if (!active || client.player == null || client.level == null) return;
        if (client.gui.screen() != null) return;
        renderedSinceTick = true;

        GizmoView v = GizmoView.of(client, client.player, partial);
        if (drag != null) {
            updateDrag(client, v);
        } else if (pose != null) {
            hoverPart = pickPart(v);
        }

        if (pose != null) drawGizmo(g, v);
        if (customPivot != null) {
            double[] c = v.project(customPivot);
            if (c != null) box(g, (int) c[0], (int) c[1], 5, COLOR_GROUP);
        }

        // 윤곽선: 선택한 것(흰색). 드래그 중에는 하나일 때만 매 프레임 새로 읽어서 따라가게 하고, 여럿이면 그리지 않는다.
        cornersBudget = OUTLINE_BUDGET;
        if (drag == null) {
            if (members.size() <= OUTLINE_MAX) {
                for (Display m : members) drawOutline(client, g, v, m, COLOR_WHITE, false);
            }
        } else if (!isMulti() && selected != null) {
            drawOutline(client, g, v, selected, COLOR_WHITE, true);
        }

        // 다중 선택: 선택된 멤버마다 작은 사각형 표시
        if (isMulti()) {
            for (Display m : members) {
                double[] s = v.project(m.position());
                if (s != null) box(g, (int) s[0], (int) s[1], 3, COLOR_WHITE);
            }
        }

        // 마우스를 올려 둔 다른 디스플레이 표시
        if (drag == null && hoverPart == null && hoverEntity != null && hoverEntity != selected) {
            double[] s = v.project(hoverEntity.position());
            if (s != null) box(g, (int) s[0], (int) s[1], 5, COLOR_HOT);
            drawOutline(client, g, v, hoverEntity, COLOR_HOT, false);
            g.centeredText(client.font, Component.translatable("dee.gizmo.hover", keyName("key.attack"), keyName("key.dee.open_editor"), keyName("key.use")), v.w() / 2, v.h() / 2 + 14, 0xFFFFE066);
        }

        // 시선에 디스플레이가 겹쳐 있으면 클릭할 때마다 다음 것으로 넘어간다는 안내
        if (drag == null && hoverPart == null && hoverStack.size() > 1) {
            g.centeredText(client.font, Component.translatable("dee.gizmo.stack", hoverStack.size(), keyName("key.attack")),
                    v.w() / 2, v.h() / 2 + 42, 0xFFB0B0B0);
        }

        // 이름을 붙여 둔 디스플레이(CustomName)면 이름을 보여 준다
        if (drag == null && hoverEntity != null && hoverEntity.hasCustomName()) {
            g.centeredText(client.font, Component.translatable("dee.gizmo.part_name", hoverEntity.getCustomName()),
                    v.w() / 2, v.h() / 2 + 28, 0xFFFFFFFF);
        }

        // 바라보는 디스플레이가 그룹에 속해 있으면 그 그룹 전체의 경계를 보여 준다
        if (drag == null && hoverEntity != null) {
            DisplayGroups.Group hoverGroup = DisplayGroups.groupOf(hoverEntity.getUUID());
            if (hoverGroup != null) drawGroupBorder(client, g, v, hoverGroup);
        }

        // 상단 안내
        Component modeName = Component.translatable("dee.gizmo.mode." + mode.name().toLowerCase(Locale.ROOT));
        g.centeredText(client.font, Component.translatable("dee.gizmo.title", modeName), v.w() / 2, 6, 0xFFFFFFFF);
        g.centeredText(client.font, Component.translatable("dee.gizmo.help",
                keyName("key.hotbar.1"), keyName("key.hotbar.2"), keyName("key.hotbar.3"),
                keyName("key.attack"), keyName("key.use")), v.w() / 2, 18, 0xFFA0A0A0);
        g.centeredText(client.font, Component.translatable("dee.gizmo.help_hint"), v.w() / 2, 30, 0xFF808080);
        int infoY = 42;
        if (showHelp) {
            g.centeredText(client.font, Component.translatable("dee.gizmo.help2",
                    keyName("key.attack"), keyName("key.dee.multi_select"), keyName("key.use"),
                    keyName("key.dee.open_editor")), v.w() / 2, 42, 0xFFA0A0A0);
            g.centeredText(client.font, Component.translatable("dee.gizmo.help3"), v.w() / 2, 54, 0xFFA0A0A0);
            g.centeredText(client.font, Component.translatable("dee.gizmo.help4"), v.w() / 2, 66, 0xFFA0A0A0);
            g.centeredText(client.font, Component.translatable("dee.gizmo.help5"), v.w() / 2, 78, 0xFFA0A0A0);
            infoY = 90;
        }
        if (mode != Mode.SCALE) {
            boolean world = (mode == Mode.MOVE) != altSpace; // 이동은 기본이 월드, 회전은 기본이 로컬
            g.centeredText(client.font, Component.translatable("dee.gizmo.space",
                    Component.translatable(world ? "dee.gizmo.space.world" : "dee.gizmo.space.local"),
                    keyName("key.dee.axis_space")), v.w() / 2, v.h() - 36, 0xFF808080);
        }
        if (isMulti()) {
            DisplayGroups.Group group = selectionGroup();
            Component info = group != null
                    ? Component.translatable("dee.gizmo.group", group.name, members.size())
                    : Component.translatable("dee.gizmo.multi", members.size());
            g.centeredText(client.font, info, v.w() / 2, infoY, 0xFFFFE066);
        }
        if (drag != null) {
            g.centeredText(client.font, Component.literal(drag.readout), v.w() / 2, v.h() / 2 + 14, 0xFFFFE066);
            if (drag.typing || drag.sticky) {
                g.centeredText(client.font, typedLine(drag), v.w() / 2, v.h() / 2 + 26, COLOR_GROUP);
            } else {
                g.centeredText(client.font, Component.translatable("dee.gizmo.drag_hint", keyName("key.dee.multi_select")),
                        v.w() / 2, v.h() / 2 + 26, 0xFF808080);
            }
        }
        drawHistory(client, g, v);
    }

    /** 입력 중인 값 표시: "> [ 1.5, 0, 0 ]". 지금 칸은 노란색 + 커서(_), 아직 안 쓴 칸은 기본값을 흐리게. */
    private static Component typedLine(Drag d) {
        String dflt = d.mode == Mode.SCALE ? "1" : "0";
        MutableComponent line = Component.literal("> [ ");
        for (int i = 0; i < 3; i++) {
            String t = d.typed[i].toString();
            boolean active = i == d.field;
            int color = active ? 0xFFFF55 : t.isEmpty() ? 0xAAAAAA : 0xFFFFFF;
            String shown = active ? t + "_" : (t.isEmpty() ? dflt : t);
            line.append(Component.literal(shown).withStyle(style -> style.withColor(color)));
            if (i < 2) line.append(Component.literal(", "));
        }
        return line.append(Component.literal(" ]"));
    }

    /** 되돌리기/다시 실행 기록 패널. 되돌리기/다시 실행/새 기록 직후 3초 동안, 그리고 도움말(H)을 켠 동안 화면 아래쪽에 보인다. */
    private static void drawHistory(Minecraft client, GuiGraphicsExtractor g, GizmoView v) {
        boolean recent = System.currentTimeMillis() - EditorHistory.changedAt() < 3000;
        if (!recent && !showHelp) return;
        List<Component> redo = EditorHistory.redoLabels(3);
        List<Component> undo = EditorHistory.undoLabels(4);
        if (redo.isEmpty() && undo.isEmpty()) return;

        int lineH = 10;
        int y = v.h() - 70 - (redo.size() + undo.size() + 1) * lineH;
        for (int i = redo.size() - 1; i >= 0; i--) { // 가장 먼 다시 실행부터 위에서 아래로
            g.centeredText(client.font, Component.translatable("dee.gizmo.history_redo", redo.get(i)), v.w() / 2, y, 0xFF707070);
            y += lineH;
        }
        g.centeredText(client.font,
                Component.translatable("dee.gizmo.history_now", EditorHistory.undoCount(), EditorHistory.redoCount()),
                v.w() / 2, y, 0xFFFFE066);
        y += lineH;
        for (int i = 0; i < undo.size(); i++) {
            g.centeredText(client.font, Component.literal("- ").append(undo.get(i)), v.w() / 2, y,
                    i == 0 ? 0xFFFFFFFF : 0xFFB0B0B0);
            y += lineH;
        }
    }

    /** 안내 문구에 넣을 키 이름. 사용자가 바꾼 키 설정이 그대로 나온다. (언어팩에 키를 직접 쓰지 않기 위함) */
    private static Component keyName(String keyMappingName) {
        return Component.keybind(keyMappingName).copy().withStyle(style -> style.withColor(0xFFFFFF));
    }

    private static void drawGizmo(GuiGraphicsExtractor g, GizmoView v) {
        Vec3 o = pivot(pose);
        double dist = Math.max(0.5, v.eye().distanceTo(o));
        double len = dist * ARM;
        Part hot = drag != null ? drag.part : hoverPart;

        if (mode == Mode.ROTATE) {
            for (int i = 0; i < 3; i++) {
                Vec3 a = axisWorld(mode, i, pose);
                Vec3[] b = basis(a);
                int color = hot == Part.values()[i] ? COLOR_HOT : AXIS_COLOR[i];
                final int n = 48;
                Vec3 prev = null;
                for (int k = 0; k <= n; k++) {
                    double ang = 2 * Math.PI * k / n;
                    Vec3 p = o.add(b[0].scale(Math.cos(ang) * len * 0.9)).add(b[1].scale(Math.sin(ang) * len * 0.9));
                    if (prev != null) worldLine(g, v, prev, p, color, 2);
                    prev = p;
                }
            }
        } else {
            double[] sign = armSigns(v, o);
            for (int i = 0; i < 3; i++) {
                Vec3 a = axisWorld(mode, i, pose);
                Vec3 tip = o.add(a.scale(len * sign[i]));
                int color = hot == Part.values()[i] ? COLOR_HOT : AXIS_COLOR[i];
                worldLine(g, v, o, tip, color, 2);
                double[] s = v.project(tip);
                if (s != null) fillBox(g, (int) s[0], (int) s[1], mode == Mode.SCALE ? 4 : 3, color);
            }
            double[] c = v.project(o);
            if (c != null) fillBox(g, (int) c[0], (int) c[1], 4, hot == Part.CENTER ? COLOR_HOT : COLOR_WHITE);
        }
        if (mode == Mode.ROTATE) {
            double[] c = v.project(o);
            if (c != null) fillBox(g, (int) c[0], (int) c[1], 2, COLOR_WHITE);
        }
    }

    /** 월드 좌표 선분을 화면에 그린다. 카메라 앞쪽(near)에서 잘라낸다. */
    private static void worldLine(GuiGraphicsExtractor g, GizmoView v, Vec3 p0, Vec3 p1, int color, int thickness) {
        double z0 = v.depth(p0);
        double z1 = v.depth(p1);
        if (z0 < NEAR && z1 < NEAR) return;
        if (z0 < NEAR) p0 = p0.add(p1.subtract(p0).scale((NEAR - z0) / (z1 - z0)));
        if (z1 < NEAR) p1 = p1.add(p0.subtract(p1).scale((NEAR - z1) / (z0 - z1)));
        double[] a = v.project(p0);
        double[] b = v.project(p1);
        if (a == null || b == null) return;

        // 화면 밖은 그리지 않는다. (가까이 가면 선이 화면보다 훨씬 길어져 fill 호출이 폭증한다)
        double[] clipped = clipToScreen(a, b, v.w(), v.h());
        if (clipped == null) return;
        double ax = clipped[0], ay = clipped[1], bx = clipped[2], by = clipped[3];
        double dx = bx - ax;
        double dy = by - ay;

        // 픽셀마다 fill 하지 않고, 같은 줄(또는 열)에 놓이는 연속 픽셀은 한 번의 fill 로 묶는다.
        // 가로/세로선은 fill 한 번, 대각선도 (화면 크기 이하의) 줄 수만큼만 호출한다.
        if (Math.abs(dx) >= Math.abs(dy)) {
            int x0 = (int) Math.round(ax), x1 = (int) Math.round(bx);
            int stepX = x1 >= x0 ? 1 : -1;
            int runStart = x0;
            int runY = Integer.MIN_VALUE;
            for (int x = x0; ; x += stepX) {
                int y = dx == 0 ? (int) Math.round(ay) : (int) Math.round(ay + dy * (x - ax) / dx);
                if (runY == Integer.MIN_VALUE) runY = y;
                if (y != runY) {
                    int prev = x - stepX;
                    g.fill(Math.min(runStart, prev), runY, Math.max(runStart, prev) + thickness, runY + thickness, color);
                    runStart = x;
                    runY = y;
                }
                if (x == x1) break;
            }
            g.fill(Math.min(runStart, x1), runY, Math.max(runStart, x1) + thickness, runY + thickness, color);
        } else {
            int y0 = (int) Math.round(ay), y1 = (int) Math.round(by);
            int stepY = y1 >= y0 ? 1 : -1;
            int runStart = y0;
            int runX = Integer.MIN_VALUE;
            for (int y = y0; ; y += stepY) {
                int x = (int) Math.round(ax + dx * (y - ay) / dy);
                if (runX == Integer.MIN_VALUE) runX = x;
                if (x != runX) {
                    int prev = y - stepY;
                    g.fill(runX, Math.min(runStart, prev), runX + thickness, Math.max(runStart, prev) + thickness, color);
                    runStart = y;
                    runX = x;
                }
                if (y == y1) break;
            }
            g.fill(runX, Math.min(runStart, y1), runX + thickness, Math.max(runStart, y1) + thickness, color);
        }
    }

    /** 선분 a-b 를 화면 사각형 [0,w]x[0,h] 로 자른다 (Liang-Barsky). 완전히 밖이면 null. {x0, y0, x1, y1} */
    private static double[] clipToScreen(double[] a, double[] b, int w, int h) {
        double dx = b[0] - a[0], dy = b[1] - a[1];
        double t0 = 0.0, t1 = 1.0;
        double[] p = {-dx, dx, -dy, dy};
        double[] q = {a[0], w - a[0], a[1], h - a[1]};
        for (int i = 0; i < 4; i++) {
            if (p[i] == 0) {
                if (q[i] < 0) return null;
            } else {
                double t = q[i] / p[i];
                if (p[i] < 0) {
                    if (t > t1) return null;
                    if (t > t0) t0 = t;
                } else {
                    if (t < t0) return null;
                    if (t < t1) t1 = t;
                }
            }
        }
        return new double[]{a[0] + t0 * dx, a[1] + t0 * dy, a[0] + t1 * dx, a[1] + t1 * dy};
    }

    // ------------------------------------------------------------------
    // 그룹 경계 (바라보는 디스플레이가 속한 그룹을 감싸는 상자)
    // ------------------------------------------------------------------

    /** 경계 계산은 비싸서(멤버마다 NBT 를 읽는다) 멤버별로 캐시하고, 한 번에 새로 읽는 수를 제한한다. */
    private static UUID boundsGroup;
    private static long boundsTime;
    private static final double[] BOUNDS = new double[6]; // minX, minY, minZ, maxX, maxY, maxZ
    private static int boundsCount;

    private static void drawGroupBorder(Minecraft client, GuiGraphicsExtractor g, GizmoView v, DisplayGroups.Group group) {
        long now = System.currentTimeMillis();
        if (!group.id.equals(boundsGroup) || now - boundsTime > 100) {
            computeGroupBounds(client, group);
            boundsGroup = group.id;
            boundsTime = now;
        }
        if (boundsCount == 0) return;

        double x0 = BOUNDS[0], y0 = BOUNDS[1], z0 = BOUNDS[2], x1 = BOUNDS[3], y1 = BOUNDS[4], z1 = BOUNDS[5];
        Vec3[] c = {
                new Vec3(x0, y0, z0), new Vec3(x1, y0, z0), new Vec3(x1, y0, z1), new Vec3(x0, y0, z1),
                new Vec3(x0, y1, z0), new Vec3(x1, y1, z0), new Vec3(x1, y1, z1), new Vec3(x0, y1, z1)
        };
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            worldLine(g, v, c[i], c[j], COLOR_GROUP, 1);         // 아래 면
            worldLine(g, v, c[4 + i], c[4 + j], COLOR_GROUP, 1); // 위 면
            worldLine(g, v, c[i], c[4 + i], COLOR_GROUP, 1);     // 기둥
        }
        g.centeredText(client.font, Component.translatable("dee.gizmo.group", group.name, boundsCount),
                v.w() / 2, v.h() / 2 + 26, COLOR_GROUP);
    }

    /** 멤버별 경계 캐시. 멤버마다 만료 시각이 달라야(아래 지터) 한 프레임에 전부 다시 계산하는 일이 없다. */
    private static final Map<UUID, double[]> MEMBER_BOUNDS = new HashMap<>();
    private static final Map<UUID, Long> MEMBER_BOUNDS_TIME = new HashMap<>();
    private static final long MEMBER_TTL_MS = 1500;
    /** 한 번 갱신할 때 NBT 를 새로 읽는 멤버 수의 상한. 나머지는 이전 값을 쓰고 다음 갱신 때 이어서 한다. */
    private static final int MEMBER_BUDGET = 8;

    private static void computeGroupBounds(Minecraft client, DisplayGroups.Group group) {
        boundsCount = 0;
        if (client.level == null || client.player == null) return;
        List<Display> found = client.level.getEntitiesOfClass(
                Display.class, client.player.getBoundingBox().inflate(64.0), d -> group.members.contains(d.getUUID()));
        BOUNDS[0] = BOUNDS[1] = BOUNDS[2] = Double.POSITIVE_INFINITY;
        BOUNDS[3] = BOUNDS[4] = BOUNDS[5] = Double.NEGATIVE_INFINITY;
        long now = System.currentTimeMillis();
        int budget = MEMBER_BUDGET;
        if (MEMBER_BOUNDS.size() > 4096) {
            MEMBER_BOUNDS.clear();
            MEMBER_BOUNDS_TIME.clear();
        }
        for (Display e : found) {
            UUID id = e.getUUID();
            double[] box = MEMBER_BOUNDS.get(id);
            Long t = MEMBER_BOUNDS_TIME.get(id);
            long ttl = MEMBER_TTL_MS + (e.getId() & 15) * 50L; // 멤버마다 만료 시각을 어긋나게 한다
            boolean stale = box == null || t == null || now - t > ttl;
            if (stale && budget > 0) {
                budget--;
                box = new double[]{Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                        Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
                addMemberBounds(client, e, box);
                MEMBER_BOUNDS.put(id, box);
                MEMBER_BOUNDS_TIME.put(id, now);
            }
            if (box == null) continue; // 아직 계산 못 한 멤버는 다음 갱신 때 들어온다
            for (int i = 0; i < 3; i++) BOUNDS[i] = Math.min(BOUNDS[i], box[i]);
            for (int i = 3; i < 6; i++) BOUNDS[i] = Math.max(BOUNDS[i], box[i]);
            boundsCount++;
        }
    }

    /**
     * 디스플레이의 로컬 상자 {x0, x1, y0, y1, z0, z1}.
     * 블록은 0~1 정육면체, 아이템은 중심 기준 1x1 의 얇은 판, 텍스트는 글자 폭/줄 수로 추정한 상자.
     */
    private static float[] localBox(Minecraft client, Display e, CompoundTag nbt) {
        float lx0, lx1, ly0, ly1, lz0, lz1;
        if (e instanceof Display.BlockDisplay) {
            lx0 = ly0 = lz0 = 0f;
            lx1 = ly1 = lz1 = 1f;
        } else if (e instanceof Display.ItemDisplay) {
            lx0 = ly0 = -0.5f;
            lx1 = ly1 = 0.5f;
            lz0 = -0.03f;
            lz1 = 0.03f;
        } else {
            // 텍스트: 1 글자 픽셀 = 1/40 블록. 가로는 가운데 정렬, 세로는 엔티티 위치에서 위로 자란다고 본다.
            int lineWidth = nbt.getIntOr("line_width", 200);
            int maxW = 8;
            int lines = 1;
            Tag element = nbt.get("text");
            if (element != null) {
                Component c = ComponentSerialization.CODEC.parse(NbtOps.INSTANCE, element).result().orElse(null);
                if (c != null) {
                    maxW = 0;
                    lines = 0;
                    for (String line : c.getString().split("\n", -1)) {
                        int w = client.font.width(line);
                        lines += Math.max(1, (int) Math.ceil(w / (double) Math.max(1, lineWidth)));
                        maxW = Math.max(maxW, Math.min(w, lineWidth));
                    }
                }
            }
            float halfW = (maxW + 2) * 0.5f * 0.025f;
            float height = (lines * 9 + 1) * 0.025f;
            lx0 = -halfW;
            lx1 = halfW;
            ly0 = 0f;
            ly1 = height;
            lz0 = -0.01f;
            lz1 = 0.01f;
        }
        return new float[]{lx0, lx1, ly0, ly1, lz0, lz1};
    }

    /**
     * 디스플레이가 화면에 보이는 범위(대략)의 월드 좌표 모서리 8개.
     * 인덱스의 비트 4 = x, 2 = y, 1 = z 가 최대쪽(1)인지. (i 와 i|bit 를 이으면 변이 된다)
     * 로컬 상자에 엔티티 방향 · translation · left · scale · right 변환을 적용한다. (빌보드는 반영하지 않는다)
     */
    private static Vec3[] worldCorners(Minecraft client, Display e) {
        CompoundTag nbt = EntityNbt.save(e);
        Pose p = readPose(nbt);
        float[] b = localBox(client, e, nbt);

        Matrix4f m = new Matrix4f().rotation(p.orientation()).translate(p.translation)
                .rotate(p.left).scale(p.scale).rotate(p.right);
        Vec3[] out = new Vec3[8];
        for (int i = 0; i < 8; i++) {
            float x = b[(i & 4) != 0 ? 1 : 0];
            float y = b[(i & 2) != 0 ? 3 : 2];
            float z = b[(i & 1) != 0 ? 5 : 4];
            Vector3f w = m.transformPosition(new Vector3f(x, y, z));
            out[i] = new Vec3(p.pos.x + w.x, p.pos.y + w.y, p.pos.z + w.z);
        }
        return out;
    }

    /** 멤버 하나의 화면에 보이는 범위를 월드 좌표 상자로 BOUNDS 에 합친다. */
    private static void addMemberBounds(Minecraft client, Display e, double[] out) {
        for (Vec3 w : worldCorners(client, e)) {
            out[0] = Math.min(out[0], w.x);
            out[1] = Math.min(out[1], w.y);
            out[2] = Math.min(out[2], w.z);
            out[3] = Math.max(out[3], w.x);
            out[4] = Math.max(out[4], w.y);
            out[5] = Math.max(out[5], w.z);
        }
    }

    // ------------------------------------------------------------------
    // 윤곽선 (선택한 것 / 바라보는 것 / 잠긴 것)
    // ------------------------------------------------------------------

    /** 윤곽선 모서리 캐시. 엔티티마다 만료 시각을 어긋나게 하고, 한 프레임에 새로 계산하는 수를 제한한다. */
    private static final Map<UUID, Vec3[]> CORNERS = new HashMap<>();
    private static final Map<UUID, Long> CORNERS_TIME = new HashMap<>();
    private static final long CORNERS_TTL_MS = 150;
    private static int cornersBudget;

    private static Vec3[] cornersOf(Minecraft client, Display e) {
        UUID id = e.getUUID();
        long now = System.currentTimeMillis();
        Vec3[] c = CORNERS.get(id);
        Long t = CORNERS_TIME.get(id);
        long ttl = CORNERS_TTL_MS + (e.getId() & 15) * 20L;
        boolean stale = c == null || t == null || now - t > ttl;
        // 처음 보는 것은 항상 계산하고, 갱신만 예산으로 제한한다. (안 그러면 윤곽선이 깜빡이며 빠진다)
        if (stale && (c == null || cornersBudget > 0)) {
            if (c != null) cornersBudget--;
            if (CORNERS.size() > 1024) {
                CORNERS.clear();
                CORNERS_TIME.clear();
            }
            c = worldCorners(client, e);
            CORNERS.put(id, c);
            CORNERS_TIME.put(id, now);
        }
        return c;
    }

    /** 디스플레이의 윤곽선(상자 12변). fresh 면 캐시를 쓰지 않고 이번 프레임의 값을 읽는다. (드래그 중 따라가게) */
    private static void drawOutline(Minecraft client, GuiGraphicsExtractor g, GizmoView v, Display e, int color, boolean fresh) {
        if (e.isRemoved()) return;
        Vec3[] c = fresh ? worldCorners(client, e) : cornersOf(client, e);
        if (c == null) return;
        for (int i = 0; i < 8; i++) {
            for (int bit = 1; bit <= 4; bit <<= 1) {
                if ((i & bit) == 0) worldLine(g, v, c[i], c[i | bit], color, 1);
            }
        }
    }

    private static void fillBox(GuiGraphicsExtractor g, int cx, int cy, int r, int color) {
        g.fill(cx - r, cy - r, cx + r + 1, cy + r + 1, color);
    }

    private static void box(GuiGraphicsExtractor g, int cx, int cy, int r, int color) {
        g.fill(cx - r, cy - r, cx + r + 1, cy - r + 1, color);
        g.fill(cx - r, cy + r, cx + r + 1, cy + r + 1, color);
        g.fill(cx - r, cy - r, cx - r + 1, cy + r + 1, color);
        g.fill(cx + r, cy - r, cx + r + 1, cy + r + 1, color);
    }
}