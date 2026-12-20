package com.dee.client;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 되돌리기 기록이 붙는 편집 동작들: 이동/회전/크기 기록, UI 편집 기록, 생성, 삭제, 복사/붙여넣기/복제, 그룹.
 * 서버로 보내는 명령은 전부 GizmoEditor.send (대기열)를 거치므로 보낸 순서가 지켜진다.
 *
 * 되돌리기로 다시 만든 엔티티는 원래 UUID 를 그대로 쓴다. (그룹/기록이 UUID 로 이어지기 때문)
 * 단, 클라이언트가 볼 수 없는 Tags 는 복원되지 않는다.
 */
final class EditorOps {
    private EditorOps() {}

    // ---- 클립보드 ----
    private static List<EntitySnapshot> clipboard = List.of();
    /** 복사 당시 그룹이었던 묶음. clipboard 의 인덱스 목록 */
    private static List<List<Integer>> clipboardGroups = List.of();
    private static Vec3 clipboardCenter = Vec3.ZERO;

    private static void say(Minecraft client, String key, Object... args) {
        DisplayEditClient.chat(client, Component.translatable(key, args));
    }

    // ------------------------------------------------------------------
    // 되돌리기 / 다시 실행
    // ------------------------------------------------------------------

    static void undo(Minecraft client) {
        Component label = EditorHistory.undo();
        if (label == null) say(client, "dee.chat.nothing_undo");
        else say(client, "dee.chat.undo", label);
    }

    static void redo(Minecraft client) {
        Component label = EditorHistory.redo();
        if (label == null) say(client, "dee.chat.nothing_redo");
        else say(client, "dee.chat.redo", label);
    }

    // ------------------------------------------------------------------
    // 기록 남기기
    // ------------------------------------------------------------------

    /** 기즈모로 이동/회전/크기를 바꾼 것. before/after 는 같은 순서의 엔티티별 모습. */
    static void recordTransform(Component label, List<EntitySnapshot> before, List<EntitySnapshot> after) {
        List<UUID> ids = new ArrayList<>();
        for (EntitySnapshot s : before) ids.add(s.id);
        EditorHistory.push(label,
                () -> {
                    for (int i = 0; i < before.size(); i++) {
                        for (String cmd : EntitySnapshot.restore(before.get(i), after.get(i))) GizmoEditor.send(cmd);
                    }
                    GizmoEditor.selectIds(ids);
                    GizmoEditor.afterOp();
                },
                () -> {
                    for (int i = 0; i < after.size(); i++) {
                        for (String cmd : EntitySnapshot.restore(after.get(i), before.get(i))) GizmoEditor.send(cmd);
                    }
                    GizmoEditor.selectIds(ids);
                    GizmoEditor.afterOp();
                });
    }

    /**
     * 편집 UI 에서 [적용] 하기 직전에 부른다. (엔티티는 아직 바뀌기 전)
     * 바뀐 뒤의 모습은 처음 되돌릴 때 그 시점의 엔티티에서 읽어 둔다.
     */
    static void recordEdit(Display entity) {
        UUID id = entity.getUUID();
        EntitySnapshot[] box = {EntitySnapshot.of(entity), null}; // [0] 이전, [1] 이후
        EditorHistory.push(Component.translatable("dee.history.edit"),
                () -> {
                    Display now = GizmoEditor.find(Minecraft.getInstance(), id);
                    if (box[1] == null && now != null) box[1] = EntitySnapshot.of(now);
                    for (String cmd : EntitySnapshot.restore(box[0], box[1])) GizmoEditor.send(cmd);
                    GizmoEditor.afterOp();
                },
                () -> {
                    if (box[1] == null) return;
                    for (String cmd : EntitySnapshot.restore(box[1], box[0])) GizmoEditor.send(cmd);
                    GizmoEditor.afterOp();
                });
    }

    /** 편집 UI 의 [생성] 으로 만든 엔티티. (UUID 를 미리 정해 summon 했다) */
    static void recordCreate(UUID id) {
        EntitySnapshot[] box = {null};
        EditorHistory.push(Component.translatable("dee.history.create"),
                () -> {
                    Display now = GizmoEditor.find(Minecraft.getInstance(), id);
                    if (now != null) box[0] = EntitySnapshot.of(now);
                    GizmoEditor.send("kill " + id);
                    GizmoEditor.deselect(List.of(id));
                    GizmoEditor.afterOp();
                },
                () -> {
                    if (box[0] == null) return;
                    GizmoEditor.send(box[0].summonCommand());
                    GizmoEditor.selectIds(List.of(id));
                    GizmoEditor.afterOp();
                });
    }

    // ------------------------------------------------------------------
    // 삭제 / 잘라내기
    // ------------------------------------------------------------------

    /** Delete 키(cut=false) 또는 Ctrl+X(cut=true). */
    static void deleteSelection(Minecraft client, boolean cut) {
        List<Display> selection = GizmoEditor.selection();
        Vec3 center = GizmoEditor.selectionPivot();
        if (selection.isEmpty() || center == null) {
            say(client, "dee.chat.no_selection");
            return;
        }
        if (cut) {
            Captured cap = capture(selection);
            clipboard = cap.snaps();
            clipboardGroups = cap.groups();
            clipboardCenter = center;
        }
        delete(selection, Component.translatable(cut ? "dee.history.cut" : "dee.history.delete"));
        say(client, cut ? "dee.chat.cut" : "dee.chat.deleted", selection.size());
    }

    /** 엔티티들을 지우고(그룹에서도 뺀다) 되돌리기 기록을 남긴다. 편집 UI 의 [삭제] 도 이걸 쓴다. */
    static void delete(List<Display> list, Component label) {
        List<EntitySnapshot> snaps = new ArrayList<>();
        List<UUID> ids = new ArrayList<>();
        Map<UUID, DisplayGroups.GroupData> groupData = new LinkedHashMap<>();
        for (Display e : list) {
            snaps.add(EntitySnapshot.of(e));
            ids.add(e.getUUID());
            DisplayGroups.Group g = DisplayGroups.groupOf(e.getUUID());
            if (g != null) groupData.putIfAbsent(g.id, DisplayGroups.dataOf(g));
        }
        List<DisplayGroups.GroupData> groups = new ArrayList<>(groupData.values());

        Runnable remove = () -> {
            for (EntitySnapshot s : snaps) {
                GizmoEditor.send(s.killCommand());
                DisplayGroups.forget(s.id);
            }
            GizmoEditor.deselect(ids);
            GizmoEditor.afterOp();
        };
        remove.run();
        EditorHistory.push(label,
                () -> {
                    for (EntitySnapshot s : snaps) GizmoEditor.send(s.summonCommand());
                    for (DisplayGroups.GroupData d : groups) DisplayGroups.restore(d);
                    GizmoEditor.selectIds(ids);
                    GizmoEditor.afterOp();
                },
                remove);
    }

    // ------------------------------------------------------------------
    // 복사 / 붙여넣기 / 복제
    // ------------------------------------------------------------------

    private record Captured(List<EntitySnapshot> snaps, List<List<Integer>> groups) {}

    private static Captured capture(List<Display> list) {
        List<EntitySnapshot> snaps = new ArrayList<>();
        Map<UUID, Integer> index = new HashMap<>();
        for (Display e : list) {
            index.put(e.getUUID(), snaps.size());
            snaps.add(EntitySnapshot.of(e));
        }
        List<List<Integer>> groups = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        for (Display e : list) {
            DisplayGroups.Group g = DisplayGroups.groupOf(e.getUUID());
            if (g == null || !seen.add(g.id)) continue;
            List<Integer> idx = new ArrayList<>();
            for (UUID m : g.members) {
                Integer i = index.get(m);
                if (i != null) idx.add(i);
            }
            if (idx.size() >= 2) groups.add(idx);
        }
        return new Captured(snaps, groups);
    }

    static void copy(Minecraft client) {
        List<Display> selection = GizmoEditor.selection();
        Vec3 center = GizmoEditor.selectionPivot();
        if (selection.isEmpty() || center == null) {
            say(client, "dee.chat.no_selection");
            return;
        }
        Captured cap = capture(selection);
        clipboard = cap.snaps();
        clipboardGroups = cap.groups();
        clipboardCenter = center;
        say(client, "dee.chat.copied", selection.size());
    }

    /** 클립보드의 중심이 십자선이 가리키는 블록 위치(없으면 앞쪽 4칸)에 오도록 붙여넣는다. */
    static void paste(Minecraft client) {
        if (clipboard.isEmpty()) {
            say(client, "dee.chat.clipboard_empty");
            return;
        }
        place(client, clipboard, clipboardGroups, clipboardCenter, cursorTarget(client),
                Component.translatable("dee.history.paste"));
    }

    /** 선택한 것을 복사해 같은 자리에서 조금(0.5칸) 옆에 붙인다. 클립보드는 건드리지 않는다. */
    static void duplicate(Minecraft client) {
        List<Display> selection = GizmoEditor.selection();
        Vec3 center = GizmoEditor.selectionPivot();
        if (selection.isEmpty() || center == null) {
            say(client, "dee.chat.no_selection");
            return;
        }
        Captured cap = capture(selection);
        place(client, cap.snaps(), cap.groups(), center, center.add(0.5, 0.0, 0.5),
                Component.translatable("dee.history.duplicate"));
    }

    static Vec3 cursorTarget(Minecraft client) {
        HitResult hit = client.hitResult;
        if (hit != null && hit.getType() == HitResult.Type.BLOCK) return hit.getLocation();
        Player player = client.player;
        return player.getEyePosition().add(player.getLookAngle().scale(4.0));
    }

    private static void place(Minecraft client, List<EntitySnapshot> source, List<List<Integer>> groups,
                              Vec3 center, Vec3 target, Component label) {
        Vec3 delta = target.subtract(center);
        List<EntitySnapshot> created = new ArrayList<>();
        for (EntitySnapshot s : source) {
            created.add(s.copyAs(UUID.randomUUID(), s.pos.add(delta)));
        }
        createAll(client, created, groups, label);
    }

    /**
     * 이미 위치까지 정해진 새 엔티티들을 만든다. groups 는 created 안의 번호 묶음이고, 같은 묶음은 새 그룹이 된다.
     * 선택을 새로 만든 것으로 바꾸고 되돌리기에 기록한다.
     */
    private static void createAll(Minecraft client, List<EntitySnapshot> created, List<List<Integer>> groups, Component label) {
        List<UUID> ids = new ArrayList<>();
        for (EntitySnapshot c : created) ids.add(c.id);
        // 복사한 것이 그룹이었다면 붙여넣은 것도 (새) 그룹으로 묶는다
        List<DisplayGroups.GroupData> groupData = new ArrayList<>();
        for (List<Integer> idx : groups) {
            List<UUID> members = new ArrayList<>();
            for (int i : idx) members.add(created.get(i).id);
            DisplayGroups.Group g = DisplayGroups.create(members, DisplayGroups.nextName());
            if (g != null) groupData.add(DisplayGroups.dataOf(g));
        }
        for (EntitySnapshot c : created) GizmoEditor.send(c.summonCommand());
        GizmoEditor.selectIds(ids);
        GizmoEditor.afterOp();

        EditorHistory.push(label,
                () -> {
                    for (EntitySnapshot c : created) GizmoEditor.send(c.killCommand());
                    for (DisplayGroups.GroupData d : groupData) DisplayGroups.disband(DisplayGroups.byId(d.id()));
                    GizmoEditor.deselect(ids);
                    GizmoEditor.afterOp();
                },
                () -> {
                    for (EntitySnapshot c : created) GizmoEditor.send(c.summonCommand());
                    for (DisplayGroups.GroupData d : groupData) DisplayGroups.restore(d);
                    GizmoEditor.selectIds(ids);
                    GizmoEditor.afterOp();
                });
        say(client, "dee.chat.pasted", created.size());
    }

    // ------------------------------------------------------------------
    // 복제 도구 (배열 / 원형 / 대칭)
    // ------------------------------------------------------------------

    enum ArrayKind { LINEAR, CIRCULAR, MIRROR }

    /** 한 번에 만들 수 있는 엔티티 수의 상한. (명령이 너무 많이 쌓이는 것을 막는다) */
    static final int ARRAY_MAX_ENTITIES = 512;

    /**
     * 선택한 것을 규칙적으로 복제한다. 기준점은 기즈모 피벗(사용자 피벗이 있으면 그것)이다.
     * LINEAR: 총 count 개가 되도록 offset 만큼씩 떨어뜨려 놓는다.
     * CIRCULAR: 총 count 개를 axis(0=X,1=Y,2=Z) 둘레로 totalDeg 도 안에 고르게 놓는다. 360 이상이면 한 바퀴를 count 등분한다.
     * MIRROR: 기준점을 지나는 axis 수직 평면에 대한 거울상 하나를 만든다. (scale 이 음수가 된다)
     * 원본은 그대로 두고, 새로 만든 것만 선택된다. 되돌리기 가능.
     */
    static void arrayTool(Minecraft client, ArrayKind kind, int count, Vec3 offset, int axis, double totalDeg, boolean rotateCopies) {
        List<Display> selection = GizmoEditor.selection();
        Vec3 pivot = GizmoEditor.selectionPivot();
        if (selection.isEmpty() || pivot == null) {
            say(client, "dee.chat.no_selection");
            return;
        }
        Captured cap = capture(selection);
        int n = cap.snaps().size();
        int copies = kind == ArrayKind.MIRROR ? 1 : Math.max(1, count - 1);
        if ((long) copies * n > ARRAY_MAX_ENTITIES) {
            say(client, "dee.chat.array_too_many", ARRAY_MAX_ENTITIES);
            return;
        }

        List<EntitySnapshot> created = new ArrayList<>();
        List<List<Integer>> groups = new ArrayList<>();
        for (int k = 1; k <= copies; k++) {
            for (EntitySnapshot s : cap.snaps()) {
                UUID id = UUID.randomUUID();
                created.add(switch (kind) {
                    case LINEAR -> s.copyAs(id, s.pos.add(offset.scale(k)));
                    case CIRCULAR -> {
                        double step = Math.abs(totalDeg) >= 360.0 ? totalDeg / Math.max(1, count)
                                : totalDeg / Math.max(1, count - 1);
                        Vector3f ax = new Vector3f(axis == 0 ? 1f : 0f, axis == 1 ? 1f : 0f, axis == 2 ? 1f : 0f);
                        Quaternionf r = new Quaternionf().rotationAxis((float) Math.toRadians(step * k), ax.x, ax.y, ax.z);
                        yield s.rotatedAbout(id, r, pivot, rotateCopies);
                    }
                    case MIRROR -> s.mirroredAcross(id, axis, axis == 0 ? pivot.x : axis == 1 ? pivot.y : pivot.z);
                });
            }
            for (List<Integer> g : cap.groups()) {
                List<Integer> idx = new ArrayList<>();
                for (int i : g) idx.add(i + (k - 1) * n);
                groups.add(idx);
            }
        }
        Component label = Component.translatable(switch (kind) {
            case LINEAR -> "dee.history.array_linear";
            case CIRCULAR -> "dee.history.array_circular";
            case MIRROR -> "dee.history.array_mirror";
        });
        createAll(client, created, groups, label);
    }

    // ------------------------------------------------------------------
    // 템플릿 (내보내기 / 가져오기)
    // ------------------------------------------------------------------

    /** 선택한 것을 이름 붙여 템플릿 파일로 저장한다. 같은 이름이 있으면 덮어쓴다. 저장했으면 true. */
    static boolean saveTemplate(Minecraft client, String name) {
        List<Display> selection = GizmoEditor.selection();
        Vec3 center = GizmoEditor.selectionPivot();
        if (selection.isEmpty() || center == null) {
            say(client, "dee.chat.no_selection");
            return false;
        }
        Captured cap = capture(selection);
        boolean ok = TemplateStore.save(name, cap.snaps(), cap.groups(), center);
        if (ok) say(client, "dee.chat.template_saved", name, selection.size());
        else say(client, "dee.chat.template_failed", name);
        return ok;
    }

    /** Ctrl+S: 바로 저장하지 않고 이름을 적는 창을 연다. 선택한 것이 없으면 창 없이 안내만 한다. */
    static void promptSaveTemplate(Minecraft client) {
        if (GizmoEditor.selection().isEmpty()) {
            say(client, "dee.chat.no_selection");
            return;
        }
        client.gui.setScreen(new TemplateNameScreen());
    }

    /** 템플릿을 십자선이 가리키는 곳(붙여넣기와 같은 규칙)에 만든다. 되돌리기 가능. */
    static void placeTemplate(Minecraft client, String name) {
        var loaded = TemplateStore.load(name);
        if (loaded.isEmpty()) {
            say(client, "dee.chat.template_missing", name);
            return;
        }
        TemplateStore.Loaded t = loaded.get();
        place(client, t.snaps(), t.groups(), t.center(), cursorTarget(client),
                Component.translatable("dee.history.import"));
    }

    // ------------------------------------------------------------------
    // 그룹
    // ------------------------------------------------------------------

    static void group(Minecraft client, List<UUID> ids) {
        if (ids.size() < 2 || DisplayGroups.exactGroup(ids) != null) return;
        Map<UUID, DisplayGroups.GroupData> olds = new LinkedHashMap<>();
        for (UUID id : ids) {
            DisplayGroups.Group g = DisplayGroups.groupOf(id);
            if (g != null) olds.putIfAbsent(g.id, DisplayGroups.dataOf(g));
        }
        DisplayGroups.Group created = DisplayGroups.create(ids, DisplayGroups.nextName());
        if (created == null) return;
        DisplayGroups.GroupData after = DisplayGroups.dataOf(created);
        List<DisplayGroups.GroupData> before = new ArrayList<>(olds.values());
        EditorHistory.push(Component.translatable("dee.history.group"),
                () -> {
                    DisplayGroups.disband(DisplayGroups.byId(after.id()));
                    for (DisplayGroups.GroupData d : before) DisplayGroups.restore(d);
                },
                () -> DisplayGroups.restore(after));
    }

    static void ungroup(Minecraft client, DisplayGroups.Group group) {
        if (group == null) return;
        DisplayGroups.GroupData data = DisplayGroups.dataOf(group);
        DisplayGroups.disband(group);
        EditorHistory.push(Component.translatable("dee.history.ungroup"),
                () -> DisplayGroups.restore(data),
                () -> DisplayGroups.disband(DisplayGroups.byId(data.id())));
    }
}