package com.dee.client;

import com.dee.DisplayEntityEditor;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * 사용자 설정. config/dee_settings.properties 에 저장한다. 클라이언트 전용이다.
 * 값은 읽을 때마다 범위 안으로 맞춘다. (파일을 손으로 고쳐도 안전하다)
 */
final class DeeSettings {
    private DeeSettings() {}

    /** 시선으로 디스플레이를 고를 수 있는 거리(블록) */
    static double reach = 8.0;
    /** 틱마다 서버로 보내는 명령 수. 서버/플러그인의 명령 제한에 걸리면 낮춘다. */
    static int outboxPerTick = 6;
    /** true 면 채팅/액션바에 진단 메시지를 띄운다. */
    static boolean debug = false;
    /** 템플릿을 ~ ~ ~ 상대 좌표로 저장한다. (데이터팩에서 원하는 위치에 만들 때) */
    static boolean exportRelative = false;
    /** 템플릿을 저장할 때 그룹을 엔티티 태그(<이름>_g<번호>)로도 남긴다. */
    static boolean exportGroupTags = false;
    /** 텍스트 디스플레이의 텍스트 칸에 쓰는 글자를 translate 값(번역 키)으로 저장한다. */
    static boolean translateInput = false;

    // 기즈모 스냅 단위. 앞은 기본(Ctrl), 뒤는 세밀(Ctrl+Shift)
    static double snapMove = 0.5, snapMoveFine = 0.1;
    static double snapRot = 15.0, snapRotFine = 5.0;
    static double snapScale = 0.25, snapScaleFine = 0.05;

    /** 설정 화면이 쓰는 숫자 항목 정의 */
    record Field(String id, double min, double max, boolean integer) {}

    static final List<Field> FIELDS = List.of(
            new Field("reach", 2, 16, false),
            new Field("outbox_per_tick", 1, 40, true),
            new Field("snap_move", 0.01, 8, false),
            new Field("snap_move_fine", 0.01, 8, false),
            new Field("snap_rot", 0.5, 90, false),
            new Field("snap_rot_fine", 0.5, 90, false),
            new Field("snap_scale", 0.01, 4, false),
            new Field("snap_scale_fine", 0.01, 4, false)
    );

    static double get(String id) {
        return switch (id) {
            case "reach" -> reach;
            case "outbox_per_tick" -> outboxPerTick;
            case "snap_move" -> snapMove;
            case "snap_move_fine" -> snapMoveFine;
            case "snap_rot" -> snapRot;
            case "snap_rot_fine" -> snapRotFine;
            case "snap_scale" -> snapScale;
            case "snap_scale_fine" -> snapScaleFine;
            default -> 0;
        };
    }

    /** 범위 안으로 맞춰서 넣는다. */
    static void set(String id, double raw) {
        for (Field f : FIELDS) {
            if (!f.id().equals(id)) continue;
            double v = Math.max(f.min(), Math.min(f.max(), raw));
            if (f.integer()) v = Math.round(v);
            switch (id) {
                case "reach" -> reach = v;
                case "outbox_per_tick" -> outboxPerTick = (int) v;
                case "snap_move" -> snapMove = v;
                case "snap_move_fine" -> snapMoveFine = v;
                case "snap_rot" -> snapRot = v;
                case "snap_rot_fine" -> snapRotFine = v;
                case "snap_scale" -> snapScale = v;
                case "snap_scale_fine" -> snapScaleFine = v;
                default -> { }
            }
            return;
        }
    }

    static void resetToDefaults() {
        reach = 8.0;
        outboxPerTick = 6;
        debug = false;
        exportRelative = false;
        exportGroupTags = false;
        translateInput = false;
        snapMove = 0.5;
        snapMoveFine = 0.1;
        snapRot = 15.0;
        snapRotFine = 5.0;
        snapScale = 0.25;
        snapScaleFine = 0.05;
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("dee_settings.properties");
    }

    static void load() {
        Path path = file();
        if (!Files.exists(path)) return;
        Properties p = new Properties();
        try {
            p.load(new StringReader(Files.readString(path, StandardCharsets.UTF_8)));
        } catch (IOException | IllegalArgumentException e) {
            DisplayEntityEditor.LOGGER.warn("Failed to read {}", path, e);
            return;
        }
        for (Field f : FIELDS) {
            String v = p.getProperty(f.id());
            if (v == null) continue;
            try {
                set(f.id(), Double.parseDouble(v.trim()));
            } catch (NumberFormatException ignored) {
                // 잘못된 값은 기본값을 그대로 둔다
            }
        }
        debug = Boolean.parseBoolean(p.getProperty("debug", "false").trim());
        exportRelative = Boolean.parseBoolean(p.getProperty("export_relative", "false").trim());
        exportGroupTags = Boolean.parseBoolean(p.getProperty("export_group_tags", "false").trim());
        translateInput = Boolean.parseBoolean(p.getProperty("translate_input", "false").trim());
    }

    static void save() {
        List<String> lines = new ArrayList<>();
        lines.add("# Display Entity Editor settings");
        for (Field f : FIELDS) {
            double v = get(f.id());
            lines.add(f.id() + "=" + (f.integer() ? String.valueOf((long) v) : String.format(Locale.ROOT, "%s", v)));
        }
        lines.add("debug=" + debug);
        lines.add("export_relative=" + exportRelative);
        lines.add("export_group_tags=" + exportGroupTags);
        lines.add("translate_input=" + translateInput);
        FileIo.writeLines(file(), lines);
    }
}
