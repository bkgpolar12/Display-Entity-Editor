package com.dee.client;

import com.dee.DisplayEntityEditor;
import com.dee.EntityNbt;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import com.mojang.math.Transformation;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Display.BlockDisplay;
import net.minecraft.world.entity.Display.ItemDisplay;
import net.minecraft.world.entity.Display.TextDisplay;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Quaternionfc;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** 클라이언트 전용 진입점. 서버에 모드가 없어도 동작한다. */
public class DisplayEditClient implements ClientModInitializer {
    /** 텍스트 영역 가장자리에 더해 주는 여유 (작은 텍스트도 쉽게 맞추기 위함) */
    private static final double MARGIN = 0.2;
    /**
     * 선택 영역 계산 결과를 재사용하는 틱 수.
     * 에디터가 편집하면(GizmoEditor.editEpoch) 바로 버리므로 길게 잡아도 된다. 이 시간은 다른 플레이어/명령 블록이
     * 바꾼 것을 따라잡는 데만 쓰인다. (이제 NBT 를 만들지 않고 렌더 상태를 직접 읽어서 한 번 계산하는 비용도 작다)
     */
    private static final int CACHE_TICKS = 40;

    /**
     * 선택용 영역. center 는 월드 좌표, half* 는 여유 포함 절반 크기(근사 판정에만 쓴다).
     * worldToLocal 이 있으면(exact) 실제 변환을 반영한 상자로 판정한다: 시선을 로컬 공간으로 옮겨
     * [localLo - localMargin, localHi + localMargin] 상자와 만나는지 본다.
     */
    private record Visual(Vec3 center, double halfW, double halfH, long time,
                          Vec3 pos, Matrix4d worldToLocal, double[] localMargin,
                          double[] localLo, double[] localHi, int epoch) {
        /** 근사 영역 */
        Visual(Vec3 center, double halfW, double halfH, long time) {
            this(center, halfW, halfH, time, null, null, null, null, null, 0);
        }

        /**
         * 캐시에 넣을 때 엔티티 위치와 편집 횟수(GizmoEditor.editEpoch)를 기억해 두는 복사본.
         * 엔티티가 움직였거나 에디터가 뭔가 편집했으면 캐시를 버린다.
         */
        Visual at(Vec3 position, int editEpoch) {
            return new Visual(center, halfW, halfH, time, position, worldToLocal, localMargin, localLo, localHi, editEpoch);
        }

        /** true 면 실제(회전/크기 반영) 상자로 판정한다. */
        boolean exact() {
            return worldToLocal != null;
        }
    }

    /** 블록 디스플레이 선택 상자에 더해 주는 여유(월드 블록 단위). 아주 얇은 판도 겨눌 수 있게 한다. */
    private static final double BLOCK_MARGIN = 0.03;
    /** 아이템 디스플레이는 모델이 얇은 경우가 많아 조금 더 넉넉하게 */
    private static final double ITEM_MARGIN = 0.08;
    /** 텍스트 판의 두께 방향 여유 */
    private static final double TEXT_DEPTH_MARGIN = 0.1;

    private final Map<Integer, Visual> visualCache = new HashMap<>();
    private static final int VISUAL_BUDGET_PER_TICK = 12;
    private int visualBudget;

    private static KeyMapping OPEN_EDITOR;
    /** 에디터 모드에서 누른 채 클릭하면 선택에 추가/제거. 기본값은 왼쪽 Ctrl 이고 조작 설정에서 바꿀 수 있다. */
    static KeyMapping MULTI_SELECT;
    /** 설정 화면 열기. 기본은 지정 안 됨(조작 설정에서 고른다). */
    private static KeyMapping OPEN_SETTINGS;

    /** "내 위치로" 지정을 기다리는 편집 초안. null 이면 대기 중이 아니다. */
    private static Draft pendingPlacement;

    /**
     * 편집 화면의 위치 지정 버튼이 호출한다.
     * UI 를 닫고 안내를 띄운 뒤, 에디터 열기 키를 누르면 그 자리의 위치가 초안에 들어간다. (ESC 로 취소)
     */
    public static void beginPlacement(Minecraft client, Draft draft) {
        pendingPlacement = draft;
        client.gui.setScreen(null);
        Component key = OPEN_EDITOR.getTranslatedKeyMessage().copy().withStyle(style -> style.withColor(0xFFFF55));
        chat(client, Component.translatable("dee.chat.place_hint", key));
    }

    /**
     * 새로 만들기 화면의 [에디터 모드] 버튼이 호출한다.
     * 초안으로 엔티티를 "지금" summon 하고(UUID 를 미리 정해 둔다), 그 엔티티로 에디터 모드를 시작한다.
     * 이후에는 평범한 기존 엔티티와 같다. (UI 로 고치거나 삭제 가능)
     */
    public static void beginEditorFromDraft(Minecraft client, Draft draft) {
        var handler = client.getConnection();
        if (handler == null) return;
        warnIfNoCommandPermission(client);
        UUID id = UUID.randomUUID();
        handler.sendCommand(draft.buildSummonCommand(id));
        client.gui.setScreen(null);
        GizmoEditor.beginPending(id);
        chat(client, Component.translatable("dee.chat.gizmo_enter"));
    }

    /** 에디터 모드가 켜진 동안 블록/아이템/엔티티 상호작용을 막을지. (클라이언트 쪽에서만) */
    private static boolean blocked(Level level) {
        return level.isClientSide() && GizmoEditor.isActive();
    }

    @Override
    public void onInitializeClient() {
        // 카테고리 번역 키: key.category.dee.main (lang 파일 참고)
        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath(DisplayEntityEditor.MOD_ID, "main"));

        // 26.3: GLFW 대신 SDL. InputConstants.Type.KEYSYM -> KEYBOARD, GLFW.GLFW_KEY_G -> InputConstants.KEY_G
        OPEN_EDITOR = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.dee.open_editor",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_G,
                category
        ));
        MULTI_SELECT = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.dee.multi_select",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_LCONTROL,
                category
        ));

        OPEN_SETTINGS = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.dee.settings",
                InputConstants.Type.KEYBOARD,
                InputConstants.UNKNOWN.getValue(),
                category
        ));
        DeeSettings.load();

        // 일시정지(ESC) 메뉴 오른쪽 아래에 설정 버튼을 붙인다. 키를 따로 지정하지 않아도 설정 화면에 들어갈 수 있다.
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (!(screen instanceof PauseScreen)) return;
            Button button = Button.builder(Component.translatable("dee.pause.settings"),
                            b -> client.gui.setScreen(new SettingsScreen(screen)))
                    .bounds(scaledWidth - 106, scaledHeight - 26, 100, 20)
                    .build();
            Screens.getWidgets(screen).add(button);
        });
        EditorShortcuts.register(category); // 되돌리기/복사/붙여넣기 등 편집 단축키 (조작 설정에서 변경 가능)

        // 빈손으로 허공을 우클릭하면 UseItemCallback 이 호출되지 않고, 디스플레이 엔티티는
        // 히트박스가 없어 UseEntityCallback 도 호출되지 않는다. 그래서 틱에서 우클릭 키를 직접 확인한다.
        // START_CLIENT_TICK 은 바닐라 입력 처리보다 먼저 실행되므로 여기서 키 입력을 소비하면 기본 동작이 막힌다.
        ClientTickEvents.START_CLIENT_TICK.register(this::onTick);

        // 기즈모는 HUD 에 그린다. (월드 렌더 API 는 버전마다 크게 바뀌어서 HUD API 만 사용)
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath(DisplayEntityEditor.MOD_ID, "gizmo"),
                // 26.4: HudElement 가 DeltaTracker 를 따로 받지 않고 GuiGraphicsExtractor#deltaTracker 로 꺼낸다.
                graphics -> GizmoEditor.render(
                        Minecraft.getInstance(), graphics, graphics.deltaTracker().getGameTimeDeltaPartialTick(false)));

        // 에디터 모드에서는 모든 블록 상호작용 차단. (크리에이티브에서 좌클릭을 누르고 있으면 블록이 연속으로
        // 부서지는데, 그것도 attack 콜백이 막는다.) 클릭 키 자체는 GizmoEditor.tick 이 소비한다.
        AttackBlockCallback.EVENT.register((player, level, hand, pos, direction) ->
                blocked(level) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseBlockCallback.EVENT.register((player, level, hand, hit) ->
                blocked(level) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseItemCallback.EVENT.register((player, level, hand) ->
                blocked(level) ? InteractionResult.FAIL : InteractionResult.PASS);
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) ->
                blocked(level) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) ->
                blocked(level) ? InteractionResult.FAIL : InteractionResult.PASS);
    }

    private void onTick(Minecraft client) {
        GizmoEditor.flush(client); // 여러 엔티티를 놓을 때 쌓아 둔 명령을 조금씩 보낸다
        Player player = client.player;
        if (player == null || client.level == null) {
            visualCache.clear();
            pendingPlacement = null;
            warnedNoPermission = false;
            EditorHistory.clear(); // 월드를 나가면 되돌리기 기록도 버린다
            GizmoEditor.exit();
            return;
        }

        while (OPEN_SETTINGS.consumeClick()) {
            if (client.gui.screen() == null) client.gui.setScreen(new SettingsScreen());
        }

        // 위치 지정 대기 중에는 다른 입력(Shift+우클릭, 새로 만들기)을 모두 막는다
        if (pendingPlacement != null) {
            handlePlacement(client, player);
            return;
        }

        // 에디터 모드: 입력은 전부 GizmoEditor 가 처리한다 (ESC 종료, 핸들 드래그, 우클릭 UI 등)
        if (GizmoEditor.isActive()) {
            boolean noScreen = client.gui.screen() == null;
            // 드래그 중에는 바라보는 것을 쓰지 않으므로 계산하지 않는다. (드래그 중에는 캐시도 계속 무효가 된다)
            Pick looked = noScreen && !GizmoEditor.isDragging() ? pickAll(client, player) : Pick.NONE;
            Display hovered = looked.primary();
            GizmoEditor.tick(client, player, hovered, looked.stack());

            // 에디터 모드 중 G
            //  - 바라보는 디스플레이가 있으면: 그 디스플레이의 편집 UI (선택해 둔 것은 상관없음)
            //  - 없으면: 새로 만들기 UI
            if (GizmoEditor.isActive() && noScreen && client.gui.screen() == null) {
                if (OPEN_EDITOR.consumeClick()) {
                    while (OPEN_EDITOR.consumeClick()) { /* 남은 눌림 소비 */ }
                    if (EditorShortcuts.ctrlDown(client)) {
                        // Ctrl+G 는 그룹 단축키(EditorShortcuts 가 처리)라서 편집 UI 는 열지 않는다
                    } else if (hovered != null) {
                        // 이미 선택된 것이면 선택 전체의 파트 목록과 함께, 아니면 이것(또는 그 그룹)만 선택하고 연다
                        GizmoEditor.openFor(client, hovered);
                    } else {
                        Vec3 p = player.position();
                        client.gui.setScreen(new DisplayEditScreen(Draft.forNew(p.x, p.y, p.z)));
                    }
                }
            }
            return;
        }

        boolean creative = client.gui.screen() == null && player.isCreative();
        boolean ready = creative && player.isShiftKeyDown();
        Display target = ready ? pick(client, player) : null;

        // Shift + 우클릭: 에디터 모드를 거치지 않고 바로 편집 UI (기존 방식 유지)
        if (target != null) {
            if (client.options.keyUse.consumeClick()) {
                // 같은 틱에 바닐라가 우클릭을 한 번 더 처리하지 않도록 눌림 상태 해제 (블록 설치 등 차단)
                client.options.keyUse.setDown(false);
                openEditorScreen(client, target);
                return;
            }
        } else if (DeeSettings.debug && ready && client.options.keyUse.isDown() && player.tickCount % 20 == 0) {
            player.sendOverlayMessage(prefixed(Component.translatable("dee.chat.not_found")));
        }

        // 키바인드 (웅크리지 않아도 됨)
        //  - 바라보는 디스플레이가 있으면: UI 없이 바로 에디터 모드
        //  - 없으면: 선택 없는 에디터 모드 (여기서 G 를 한 번 더 누르면 새로 만들기 UI)
        // 눌림은 항상 소비한다.
        while (OPEN_EDITOR.consumeClick()) {
            if (!creative) {
                chat(client, Component.translatable("dee.chat.creative_only"));
                continue;
            }
            Display t = target != null ? target : pick(client, player);
            if (t != null) {
                GizmoEditor.begin(t);
                chat(client, Component.translatable("dee.chat.gizmo_enter"));
                return;
            }
            // 바라보는 디스플레이가 없으면: 먼저 선택 없는 에디터 모드로 들어간다.
            // (에디터 모드 중 G 를 한 번 더 누르면 위쪽 분기에서 새로 만들기 UI 가 열린다)
            GizmoEditor.beginEmpty();
            chat(client, Component.translatable("dee.chat.gizmo_enter"));
            return;
        }
    }

    /**
     * 위치 지정 대기 처리.
     * - ESC: 바닐라가 일시정지 메뉴를 먼저 열어 버리므로, 그 메뉴를 감지해 편집기로 되돌린다.
     * - 에디터 열기 키: 지금 서 있는 위치를 초안에 넣고 편집기로 돌아간다.
     */
    private void handlePlacement(Minecraft client, Player player) {
        Draft draft = pendingPlacement;

        if (client.gui.screen() instanceof PauseScreen) {
            pendingPlacement = null;
            client.gui.setScreen(new DisplayEditScreen(draft));
            chat(client, Component.translatable("dee.chat.place_cancel"));
            return;
        }

        // 인벤토리 등 다른 화면이 열려 있으면 그대로 대기
        if (client.gui.screen() != null) return;

        if (OPEN_EDITOR.consumeClick()) {
            while (OPEN_EDITOR.consumeClick()) { /* 남은 눌림 소비 */ }
            Vec3 p = player.position();
            draft.setPos(p.x, p.y, p.z);
            pendingPlacement = null;
            client.gui.setScreen(new DisplayEditScreen(draft));
            chat(client, Component.translatable("dee.chat.place_done",
                    String.format(Locale.ROOT, "%.2f", p.x), String.format(Locale.ROOT, "%.2f", p.y), String.format(Locale.ROOT, "%.2f", p.z)));
        }
    }

    /** (공통) 서버 없이 클라이언트 엔티티의 현재 NBT 를 전부 읽어 Draft 로 만들고 편집 화면을 연다. */
    static void openEditorScreen(Minecraft client, Display target) {
        CompoundTag nbt = EntityNbt.save(target);
        mergeServerTags(client, target, nbt);
        Draft.Type type = target instanceof BlockDisplay ? Draft.Type.BLOCK
                : target instanceof ItemDisplay ? Draft.Type.ITEM : Draft.Type.TEXT;
        client.gui.setScreen(new DisplayEditScreen(new Draft(target.getStringUUID(), nbt, type)));
    }

    /**
     * 스코어보드 태그(Tags)는 서버에만 있고 클라이언트 엔티티로 동기화되지 않는다.
     * 싱글플레이(통합 서버)에서는 서버 쪽 같은 엔티티에서 읽어 와서 nbt 에 넣는다.
     * 멀티플레이에서는 읽을 수 없으므로 그대로 둔다. (적용은 /tag add|remove 라서 기존 태그는 지워지지 않는다)
     */
    static void mergeServerTags(Minecraft client, Display target, CompoundTag nbt) {
        var server = client.getSingleplayerServer();
        if (server == null) return;
        try {
            for (ServerLevel level : server.getAllLevels()) {
                Entity serverEntity = level.getEntity(target.getUUID());
                if (serverEntity == null) continue;
                Tag tags = EntityNbt.save(serverEntity).get("Tags");
                if (tags != null) nbt.put("Tags", tags);
                return;
            }
        } catch (RuntimeException ignored) {
            // 서버 스레드와 겹쳐 읽다 실패해도 편집은 계속할 수 있다
        }
    }

    private static Component prefixed(Component message) {
        return message;
    }

    /** 이번 접속에서 명령 권한 경고를 이미 띄웠는지. 월드를 나가면 다시 띄울 수 있게 풀린다. */
    private static boolean warnedNoPermission;

    /**
     * 모든 편집은 명령(summon / data modify / kill ...)으로 서버에 보내므로 OP 권한(게임마스터)이 없으면 적용되지 않는다.
     * 서버가 실패를 알려 주는 방식에만 기대지 않고, 보내기 전에 클라이언트가 아는 권한으로 한 번 안내한다.
     */
    static void warnIfNoCommandPermission(Minecraft client) {
        if (warnedNoPermission || client.player == null) return;
        if (client.player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) return;
        warnedNoPermission = true;
        chat(client, Component.translatable("dee.chat.no_permission"));
    }

    static void chat(Minecraft client, Component message) {
        if (client.player != null) client.player.sendSystemMessage(prefixed(message));
    }

    // ------------------------------------------------------------------
    // 타겟 선택
    // ------------------------------------------------------------------

    /** 후보 중 가장 좋은 것을 고르는 도우미. 근사 영역(text/item)과 블록 상자를 따로 들고 있다가 가까운 쪽을 고른다. */
    private static final class Best {
        Display approx;
        double score = Double.MAX_VALUE;
        double along = Double.MAX_VALUE;
        Display block;
        double blockDist = Double.MAX_VALUE;

        Display result() {
            // 근사 영역과 블록 상자가 둘 다 맞으면 눈에 더 가까운 쪽
            if (block != null && (approx == null || blockDist <= along)) return block;
            return approx;
        }
    }

    /**
     * 디스플레이 엔티티는 히트박스가 없어 일반 크로스헤어 타겟팅이 안 된다.
     * 그래서 각 text_display / block_display 의 화면상 텍스트 영역을 계산해서, 시선이 그 영역에 가장 가깝게 지나가는 것을 고른다.
     */
    private Display pick(Minecraft client, Player player) {
        return pickAll(client, player).primary();
    }

    /** 시선이 닿는 후보를 눈에서 가까운 순으로 쌓은 목록(stack)과, 그중 가장 먼저 고를 것(primary). */
    record Pick(Display primary, List<Display> stack) {
        static final Pick NONE = new Pick(null, List.of());
    }

    private record Candidate(Display entity, double dist) {}

    /**
     * pick 과 같은 판정을 하되, 시선이 닿는 모든 후보를 거리순으로 함께 돌려준다.
     * 샌드위치처럼 겹쳐 있어서 앞의 것에 가려진 디스플레이도 이 목록에 들어 있어, 에디터가 한 번 더 클릭해 다음 것을 고를 수 있다.
     */
    private Pick pickAll(Minecraft client, Player player) {
        Vec3 eye = player.getEyePosition();
        Vec3 dir = player.getViewVector(1.0f);

        // 시선 앞에 블록이 있으면 그 뒤의 엔티티는 무시
        HitResult blockHit = player.pick(DeeSettings.reach, 1.0f, false);
        double blockDist = blockHit.getType() == HitResult.Type.MISS
                ? Double.MAX_VALUE : blockHit.getLocation().distanceTo(eye);

        AABB area = player.getBoundingBox().inflate(DeeSettings.reach + 4.0);
        visualBudget = VISUAL_BUDGET_PER_TICK;
        long now = client.level.getGameTime();

        Best target = new Best();
        List<Candidate> candidates = new ArrayList<>();
        for (Display e : client.level.getEntitiesOfClass(Display.class, area, x -> x instanceof TextDisplay || x instanceof BlockDisplay || x instanceof ItemDisplay)) {
            Visual v = visualOf(client, e, now);
            if (v == null) continue;

            if (v.exact()) {
                double t = rayHit(v, eye, dir);
                if (t < 0 || t > DeeSettings.reach || t > blockDist + 0.25) continue;
                candidates.add(new Candidate(e, t));
                if (t < target.blockDist) {
                    target.block = e;
                    target.blockDist = t;
                }
                continue;
            }

            Vec3 rel = v.center().subtract(eye);
            double along = rel.dot(dir);
            if (along < 0 || along > DeeSettings.reach + v.halfW() || along > blockDist + v.halfW() + 0.5) continue;

            // 시선 직선에서 영역 중심까지의 어긋남 (세로/가로를 영역 크기로 나눠 비교)
            Vec3 off = rel.subtract(dir.scale(along));
            double score = Math.max(Math.abs(off.y) / v.halfH(), Math.hypot(off.x, off.z) / v.halfW());
            if (score <= 1.0) {
                candidates.add(new Candidate(e, along));
                if (score < target.score) {
                    target.approx = e;
                    target.score = score;
                    target.along = along;
                }
            }
        }
        Display primary = target.result();
        if (primary == null) return Pick.NONE;
        candidates.sort(Comparator.comparingDouble(Candidate::dist));
        List<Display> stack = new ArrayList<>(candidates.size());
        for (Candidate c : candidates) stack.add(c.entity());
        if (!stack.contains(primary)) stack.add(0, primary);
        return new Pick(primary, stack);
    }

    /**
     * 선택 영역 계산. block / item / 고정 방향 text 는 회전과 크기를 반영한 실제 상자(exactVisual)로,
     * 카메라를 따라 도는 빌보드 text 와 변환을 뒤집을 수 없는 경우만 회전을 무시한 근사로 판정한다.
     * - text_display: 엔티티 위치에서 위로 자라고(바닥이 위치), 글자 1픽셀 = 0.025 블록 × transformation.scale
     * - block_display: 엔티티 위치(모서리)에서 +x/+y/+z 방향으로 scale 만큼 자란다
     * - item_display: 엔티티 위치를 중심으로 퍼진다
     */
    private Visual visualOf(Minecraft client, Display e, long now) {
        Visual cached = visualCache.get(e.getId());
        // 엔티티마다 만료 시각을 어긋나게 해서(지터) 한 틱에 전부 다시 계산하는 일을 막는다
        if (cached != null && now - cached.time() < CACHE_TICKS + (e.getId() & 7)
                && e.position().equals(cached.pos()) && cached.epoch() == GizmoEditor.editEpoch()) return cached;
        // 틱마다 "갱신"하는 수만 제한한다. 넘으면 이전 값을 쓰고 다음 틱에 이어서 한다.
        // 캐시가 아직 없는 엔티티는 항상 계산한다. (예산 때문에 선택 후보에서 빠지면 G 가 가끔 안 먹는다)
        if (cached != null) {
            if (visualBudget <= 0) return cached;
            visualBudget--;
        }
        if (visualCache.size() > 4096) visualCache.clear();

        // NBT 를 만들지 않고 클라이언트 엔티티의 렌더 상태를 직접 읽는다. (get(1.0) = 보간이 끝난 현재 값)
        Display.RenderState state = e.renderState();
        if (state == null) return cached; // 아직 첫 틱 전이라 렌더 상태가 없다. 다음 틱에 다시 시도한다
        Transformation tr = state.transformation().get(1.0f);
        boolean fixed = state.billboardConstraints() == Display.BillboardConstraints.FIXED;

        Visual visual = null;
        if (e instanceof BlockDisplay) {
            // 블록 모델: 로컬 (0,0,0)~(1,1,1)
            visual = exactVisual(e, fixed, tr, now,
                    new double[]{0, 0, 0}, new double[]{1, 1, 1}, new double[]{BLOCK_MARGIN, BLOCK_MARGIN, BLOCK_MARGIN});
        } else if (e instanceof ItemDisplay) {
            // 아이템 모델: 엔티티 위치를 중심으로 한 로컬 -0.5 ~ 0.5
            visual = exactVisual(e, fixed, tr, now,
                    new double[]{-0.5, -0.5, -0.5}, new double[]{0.5, 0.5, 0.5},
                    new double[]{ITEM_MARGIN, ITEM_MARGIN, ITEM_MARGIN});
        } else if (fixed && e instanceof TextDisplay td) {
            // 텍스트 판: x 는 가운데 정렬, y 는 바닥(0)에서 위로, 두께는 거의 0. (1픽셀 = 0.025 블록, 변환 크기는 행렬이 반영한다)
            double[] px = textPixels(client, td);
            double w = px[0] * 0.025;
            double h = px[1] * 0.025;
            visual = exactVisual(e, fixed, tr, now,
                    new double[]{-w / 2, 0, 0}, new double[]{w / 2, h, 0},
                    new double[]{MARGIN, MARGIN, TEXT_DEPTH_MARGIN});
        }

        if (visual == null) {
            // 대비책: 회전을 무시한 근사. (변환 행렬을 뒤집을 수 없을 때, 또는 카메라를 따라 도는 빌보드 텍스트)
            double tx = tr.translation().x(), ty = tr.translation().y(), tz = tr.translation().z();
            double sx = tr.scale().x(), sy = tr.scale().y(), sz = tr.scale().z();
            if (e instanceof BlockDisplay) {
                // 음수 scale 도 부호 그대로 더하면 중심이 맞는다
                Vec3 center = e.position().add(tx + sx / 2, ty + sy / 2, tz + sz / 2);
                visual = new Visual(center,
                        Math.max(Math.abs(sx), Math.abs(sz)) / 2 + MARGIN, Math.abs(sy) / 2 + MARGIN, now);
            } else if (e instanceof ItemDisplay) {
                Vec3 center = e.position().add(tx, ty, tz);
                visual = new Visual(center,
                        Math.max(Math.abs(sx), Math.abs(sz)) / 2 + MARGIN, Math.abs(sy) / 2 + MARGIN, now);
            } else if (e instanceof TextDisplay td) {
                double[] px = textPixels(client, td);
                double w = px[0] * 0.025 * Math.abs(sx);
                double h = px[1] * 0.025 * Math.abs(sy);
                Vec3 center = e.position().add(tx, ty, tz).add(0, h / 2, 0);
                visual = new Visual(center, w / 2 + MARGIN, h / 2 + MARGIN, now);
            } else {
                return null;
            }
        }
        visual = visual.at(e.position(), GizmoEditor.editEpoch());
        visualCache.put(e.getId(), visual);
        return visual;
    }

    /** text_display 의 글자 영역 크기(픽셀): {가로, 세로}. 줄 바꿈은 line_width 로 계산한다. */
    private static double[] textPixels(Minecraft client, TextDisplay td) {
        List<FormattedCharSequence> lines = client.font.split(td.getText(), Math.max(1, td.getLineWidth()));
        int widthPx = 0;
        for (FormattedCharSequence line : lines) widthPx = Math.max(widthPx, client.font.width(line));
        int heightPx = Math.max(1, lines.size()) * (client.font.lineHeight + 1);
        return new double[]{widthPx, heightPx};
    }

    /**
     * 디스플레이가 실제로 그려지는 모습의 상자. (block / item / 고정 방향 text 공용)
     * 모델은 로컬 상자 [lo, hi] 이고, 화면에는 엔티티 방향 · translation · left_rotation · scale · right_rotation
     * 순서로 변환되어 나온다. (GizmoEditor 의 변환 순서와 같다) 이 변환의 역행렬을 들고 있다가,
     * 시선을 로컬 공간으로 옮겨 상자와 만나는지 본다. 회전과 비균등 크기가 그대로 반영된다.
     * worldMargin 은 축마다 월드 블록 단위의 여유다. 변환을 뒤집을 수 없으면(크기 0) null.
     * 빌보드(fixed 가 아닌 것)는 카메라 방향을 따라가므로 엔티티 방향은 쓰지 않는다. (근사)
     */
    private static Visual exactVisual(Display e, boolean fixed, Transformation tr, long now,
                                      double[] lo, double[] hi, double[] worldMargin) {
        Quaterniond orientation = new Quaterniond();
        if (fixed) {
            orientation.rotationYXZ(-Math.toRadians(e.getYRot()), Math.toRadians(e.getXRot()), 0.0);
        }

        Vec3 p = e.position();
        Matrix4d model = new Matrix4d().translation(p.x, p.y, p.z)
                .rotate(orientation)
                .translate(tr.translation().x(), tr.translation().y(), tr.translation().z())
                .rotate(quat(tr.leftRotation()))
                .scale(tr.scale().x(), tr.scale().y(), tr.scale().z())
                .rotate(quat(tr.rightRotation()));
        if (Math.abs(model.determinant()) < 1e-12) return null;

        // 월드에서 본 로컬 축 하나의 길이. 로컬 여유 = 월드 여유 / 축 길이
        double[] margin = {
                worldMargin[0] / Math.max(1e-6, Math.sqrt(model.m00() * model.m00() + model.m01() * model.m01() + model.m02() * model.m02())),
                worldMargin[1] / Math.max(1e-6, Math.sqrt(model.m10() * model.m10() + model.m11() * model.m11() + model.m12() * model.m12())),
                worldMargin[2] / Math.max(1e-6, Math.sqrt(model.m20() * model.m20() + model.m21() * model.m21() + model.m22() * model.m22()))
        };
        Vector3d c = model.transformPosition(new Vector3d((lo[0] + hi[0]) / 2, (lo[1] + hi[1]) / 2, (lo[2] + hi[2]) / 2));
        return new Visual(new Vec3(c.x, c.y, c.z), 0, 0, now, null, model.invert(new Matrix4d()), margin, lo, hi, 0);
    }

    private static Quaterniond quat(Quaternionfc q) {
        Quaterniond d = new Quaterniond(q.x(), q.y(), q.z(), q.w());
        if (d.lengthSquared() < 1e-8) return d.identity();
        return d.normalize();
    }

    /** 시선이 디스플레이의 실제 상자와 처음 만나는 거리. 만나지 않으면 -1. (눈이 상자 안이면 0) */
    private static double rayHit(Visual v, Vec3 eye, Vec3 dir) {
        Vector3d o = v.worldToLocal().transformPosition(new Vector3d(eye.x, eye.y, eye.z));
        Vector3d d = v.worldToLocal().transformDirection(new Vector3d(dir.x, dir.y, dir.z));
        double[] oo = {o.x, o.y, o.z};
        double[] dd = {d.x, d.y, d.z};
        double near = Double.NEGATIVE_INFINITY;
        double far = Double.POSITIVE_INFINITY;
        for (int i = 0; i < 3; i++) {
            double lo = v.localLo()[i] - v.localMargin()[i];
            double hi = v.localHi()[i] + v.localMargin()[i];
            if (Math.abs(dd[i]) < 1e-12) {
                if (oo[i] < lo || oo[i] > hi) return -1;
                continue;
            }
            double t1 = (lo - oo[i]) / dd[i];
            double t2 = (hi - oo[i]) / dd[i];
            near = Math.max(near, Math.min(t1, t2));
            far = Math.min(far, Math.max(t1, t2));
        }
        // 로컬 공간 시선 방향은 단위 길이가 아니지만, 선형 변환이라 t 는 월드 거리와 같다
        if (near > far || far < 0) return -1;
        return Math.max(near, 0.0);
    }
}