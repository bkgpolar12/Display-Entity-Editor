package com.dee.client;

import com.dee.TemplateNames;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 템플릿(내보낸 디스플레이 묶음) 저장소. 클라이언트 전용이다.
 * config/dee_templates/이름.mcfunction 에 저장한다. 그냥 summon 명령 모음이라서 데이터팩 함수로도 쓸 수 있고,
 * 파일을 그대로 다른 사람에게 줘도 된다. 에디터가 쓰는 정보는 # 주석(마인크래프트가 무시한다)에 넣는다.
 *
 *   # dee-template 1
 *   # dee:center x y z            붙여넣을 때 이 점이 십자선 위치에 온다
 *   # dee:group TAB 0,1,2         그룹. 번호는 파일의 summon 줄 순서(0부터)
 *   summon text_display x y z {...}
 *
 * 상대 좌표로 저장하면(설정) summon 줄이 `summon text_display ~dx ~dy ~dz {...}` 이 되고 center 는 0 0 0 이다.
 * 그룹을 태그로 내보내면(설정) 같은 그룹의 엔티티에 `<이름>_g<번호>` 태그가 붙는다. (에디터 주석은 그대로 둔다)
 */
final class TemplateStore {
    private TemplateStore() {}

    private static final String EXT = ".mcfunction";
    private static final String CENTER = "# dee:center ";
    private static final String GROUP = "# dee:group ";
    private static final String RELATIVE = "# dee:relative";

    /** 목록용 요약. sx/sy/sz 는 부품 위치의 가로·세로·깊이(블록), types 는 "text_display ×3, block_display ×2" 같은 구성. */
    record Info(String name, int count, long modified, double sx, double sy, double sz, String types) {}

    record Loaded(List<EntitySnapshot> snaps, List<List<Integer>> groups, Vec3 center) {}

    static Path dir() {
        return FabricLoader.getInstance().getConfigDir().resolve("dee_templates");
    }

    /** 저장 이름으로 정리한다. "폴더/이름" 으로 한 단계 폴더를 쓸 수 있다. 쓸 수 있는 글자가 없으면 null. (TemplateNames 참고) */
    static String sanitize(String raw) {
        return TemplateNames.sanitize(raw);
    }

    private static Path pathOf(String name) {
        return dir().resolve(name + EXT);
    }

    static boolean exists(String name) {
        return Files.exists(pathOf(name));
    }

    /** 저장된 템플릿 목록. 최근에 만든 것이 앞. 폴더(한 단계) 안의 것도 "폴더/이름" 으로 포함한다. */
    static List<Info> list() {
        List<Info> out = new ArrayList<>();
        Path d = dir();
        if (!Files.isDirectory(d)) return out;
        try (Stream<Path> files = Files.walk(d, 2)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                if (!Files.isRegularFile(f)) continue;
                String rel = d.relativize(f).toString().replace('\\', '/');
                if (!rel.toLowerCase(Locale.ROOT).endsWith(EXT)) continue;
                out.add(summarize(rel.substring(0, rel.length() - EXT.length()), f));
            }
        } catch (IOException ignored) {
            // 목록을 못 읽으면 빈 목록
        }
        out.sort(Comparator.comparingLong(Info::modified).reversed());
        return out;
    }

    /** 파일 하나를 훑어 개수, 크기, 구성을 모은다. (NBT 는 읽지 않고 앞의 네 칸만 본다) */
    private static Info summarize(String name, Path f) {
        int count = 0;
        long modified = 0;
        double[] lo = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
        double[] hi = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        Map<String, Integer> types = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                if (!line.startsWith("summon ")) continue;
                count++;
                String[] head = line.split("\\s+", 6);
                if (head.length < 5) continue;
                types.merge(head[1].replace("minecraft:", ""), 1, Integer::sum);
                try {
                    for (int i = 0; i < 3; i++) {
                        double v = EntitySnapshot.parseCoord(head[2 + i]);
                        lo[i] = Math.min(lo[i], v);
                        hi[i] = Math.max(hi[i], v);
                    }
                } catch (NumberFormatException ignored) {
                    // 읽을 수 없는 좌표는 크기 계산에서 뺀다
                }
            }
            modified = Files.getLastModifiedTime(f).toMillis();
        } catch (IOException ignored) {
            // 못 읽는 파일도 목록에는 0개로 보여 준다
        }
        boolean any = lo[0] <= hi[0];
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : types.entrySet()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(e.getKey()).append(" ×").append(e.getValue());
        }
        return new Info(name, count, modified,
                any ? hi[0] - lo[0] : 0, any ? hi[1] - lo[1] : 0, any ? hi[2] - lo[2] : 0, sb.toString());
    }

    /** 저장한다. 같은 이름이 있으면 덮어쓴다. 실패하면 false. */
    static boolean save(String name, List<EntitySnapshot> snaps, List<List<Integer>> groups, Vec3 center) {
        boolean relative = DeeSettings.exportRelative;
        List<EntitySnapshot> out = new ArrayList<>(snaps);
        if (DeeSettings.exportGroupTags) {
            String base = name.replaceAll("[^A-Za-z0-9_.+-]", "_");
            for (int g = 0; g < groups.size(); g++) {
                for (int idx : groups.get(g)) {
                    if (idx >= 0 && idx < out.size()) out.set(idx, out.get(idx).withExtraTag(base + "_g" + g));
                }
            }
        }

        List<String> lines = new ArrayList<>();
        lines.add("# dee-template 1");
        if (relative) {
            lines.add(RELATIVE);
            lines.add(CENTER + "0 0 0"); // 상대 좌표라서 중심이 곧 기준점(~ ~ ~)이다
        } else {
            lines.add(String.format(Locale.ROOT, "%s%.5f %.5f %.5f", CENTER, center.x, center.y, center.z));
        }
        for (List<Integer> g : groups) {
            StringBuilder sb = new StringBuilder(GROUP).append('\t');
            for (int i = 0; i < g.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(g.get(i));
            }
            lines.add(sb.toString());
        }
        for (EntitySnapshot s : out) lines.add(relative ? s.exportCommand(center) : s.exportCommand());
        return FileIo.writeLines(pathOf(name), lines);
    }

    /** 불러온다. 파일이 없거나 쓸 수 있는 summon 줄이 하나도 없으면 empty. 읽을 수 없는 줄은 건너뛴다. */
    static Optional<Loaded> load(String name) {
        Path f = pathOf(name);
        if (!Files.exists(f)) return Optional.empty();
        List<String> lines;
        try {
            lines = Files.readAllLines(f, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return Optional.empty();
        }

        List<EntitySnapshot> snaps = new ArrayList<>();
        List<List<Integer>> groups = new ArrayList<>();
        Vec3 center = null;
        // 그룹 번호는 파일의 summon 줄 순서 기준이다. 못 읽은 줄이 있으면 번호가 어긋나지 않게 대응표를 만든다.
        List<Integer> lineToSnap = new ArrayList<>();
        List<String> groupLines = new ArrayList<>();
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith(CENTER)) {
                String[] p = line.substring(CENTER.length()).trim().split("\\s+");
                if (p.length == 3) {
                    try {
                        center = new Vec3(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]));
                    } catch (NumberFormatException ignored) {
                        // 중심은 아래에서 평균으로 대신한다
                    }
                }
            } else if (line.startsWith(GROUP)) {
                groupLines.add(line.substring(GROUP.length()));
            } else if (line.startsWith("summon ")) {
                Optional<EntitySnapshot> s = EntitySnapshot.fromSummon(line);
                if (s.isPresent()) {
                    lineToSnap.add(snaps.size());
                    snaps.add(s.get());
                } else {
                    lineToSnap.add(-1);
                }
            }
        }
        if (snaps.isEmpty()) return Optional.empty();

        for (String g : groupLines) {
            String body = g.trim();
            List<Integer> idx = new ArrayList<>();
            for (String part : body.split(",")) {
                try {
                    int n = Integer.parseInt(part.trim());
                    if (n >= 0 && n < lineToSnap.size() && lineToSnap.get(n) >= 0) idx.add(lineToSnap.get(n));
                } catch (NumberFormatException ignored) {
                    // 깨진 번호는 건너뛴다
                }
            }
            if (idx.size() >= 2) groups.add(idx);
        }

        if (center == null) {
            Vec3 sum = Vec3.ZERO;
            for (EntitySnapshot s : snaps) sum = sum.add(s.pos);
            center = sum.scale(1.0 / snaps.size());
        }
        return Optional.of(new Loaded(snaps, groups, center));
    }

    static boolean delete(String name) {
        try {
            Path file = pathOf(name);
            boolean deleted = Files.deleteIfExists(file);
            // 폴더가 비면 폴더도 지운다. (templates 폴더 자체는 남긴다)
            Path parent = file.getParent();
            if (deleted && parent != null && !parent.equals(dir())) {
                try (Stream<Path> rest = Files.list(parent)) {
                    if (rest.findAny().isEmpty()) Files.deleteIfExists(parent);
                }
            }
            return deleted;
        } catch (IOException e) {
            return false;
        }
    }
}