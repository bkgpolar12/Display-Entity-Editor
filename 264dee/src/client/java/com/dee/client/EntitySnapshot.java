package com.dee.client;

import com.dee.EntityNbt;
import com.dee.TransformMath;
import net.minecraft.client.Minecraft;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.Display;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * 디스플레이 엔티티 하나의 "그 순간의 모습". 되돌리기/복사/붙여넣기가 쓴다.
 * Tags 는 서버에만 있어서 싱글플레이(통합 서버)에서만 담긴다. 멀티플레이에서는 태그가 빠진다.
 * CustomName / CustomNameVisible / Glowing 은 클라이언트에 동기화되므로 어디서나 담긴다.
 */
final class EntitySnapshot {
    /** 보존/복원하는 NBT 키. Pos / Rotation 은 따로 가진다. */
    static final String[] KEYS = {
            "text", "line_width", "background", "text_opacity", "alignment", "shadow", "see_through",
            "default_background", "block_state", "item", "item_display", "transformation", "billboard",
            "brightness", "view_range", "shadow_radius", "shadow_strength", "glow_color_override",
            "width", "height", "interpolation_duration", "teleport_duration",
            // 모든 엔티티 공통. (Tags 는 싱글플레이에서만 읽을 수 있다. DisplayEditClient.mergeServerTags 참고)
            "Tags", "CustomName", "CustomNameVisible", "Glowing"
    };

    final UUID id;
    /** summon 에 쓰는 엔티티 ID: text_display / block_display / item_display */
    final String type;
    final Vec3 pos;
    final float yaw;
    final float pitch;
    final CompoundTag data;

    private EntitySnapshot(UUID id, String type, Vec3 pos, float yaw, float pitch, CompoundTag data) {
        this.id = id;
        this.type = type;
        this.pos = pos;
        this.yaw = yaw;
        this.pitch = pitch;
        this.data = data;
    }

    static EntitySnapshot of(Display e) {
        CompoundTag full = EntityNbt.save(e);
        DisplayEditClient.mergeServerTags(Minecraft.getInstance(), e, full);
        CompoundTag data = new CompoundTag();
        for (String key : KEYS) {
            Tag t = full.get(key);
            if (t != null) data.put(key, t.copy());
        }
        String type = e instanceof Display.BlockDisplay ? "block_display"
                : e instanceof Display.ItemDisplay ? "item_display" : "text_display";
        return new EntitySnapshot(e.getUUID(), type, e.position(), e.getYRot(), e.getXRot(), data);
    }

    /** 위치와 transformation 만 바꾼 복사본. */
    EntitySnapshot with(Vec3 newPos, Tag transformation) {
        CompoundTag d = data.copy();
        if (transformation != null) d.put("transformation", transformation);
        return new EntitySnapshot(id, type, newPos, yaw, pitch, d);
    }

    /** 다른 UUID / 위치로 붙여넣기 위한 복사본. */
    EntitySnapshot copyAs(UUID newId, Vec3 newPos) {
        return new EntitySnapshot(newId, type, newPos, yaw, pitch, data.copy());
    }

    /** 이 모습 그대로 엔티티를 (같은 UUID 로) 만드는 명령. */
    String summonCommand() {
        CompoundTag nbt = data.copy();
        nbt.put("UUID", new IntArrayTag(UUIDUtil.uuidToIntArray(id)));
        ListTag rot = new ListTag();
        rot.add(FloatTag.valueOf(yaw));
        rot.add(FloatTag.valueOf(pitch));
        nbt.put("Rotation", rot);
        return String.format(Locale.ROOT, "summon %s %.5f %.5f %.5f %s", type, pos.x, pos.y, pos.z, nbt);
    }

    /**
     * 내보내기용 summon 명령. summonCommand 와 같지만 UUID 가 없다.
     * (같은 파일을 여러 번 실행하거나 다른 월드에서 써도 UUID 가 겹치지 않는다)
     */
    String exportCommand() {
        return exportCommand(null);
    }

    /**
     * origin 이 null 이 아니면 위치를 origin 기준 상대 좌표(~dx ~dy ~dz)로 쓴다.
     * 데이터팩 함수에서 `execute positioned <x y z> run function ...` 처럼 원하는 위치에서 실행하면 그 자리에 만들어진다.
     * (Rotation 은 절대 값 그대로다)
     */
    String exportCommand(Vec3 origin) {
        CompoundTag nbt = data.copy();
        ListTag rot = new ListTag();
        rot.add(FloatTag.valueOf(yaw));
        rot.add(FloatTag.valueOf(pitch));
        nbt.put("Rotation", rot);
        if (origin == null) {
            return String.format(Locale.ROOT, "summon %s %.5f %.5f %.5f %s", type, pos.x, pos.y, pos.z, nbt);
        }
        return String.format(Locale.ROOT, "summon %s %s %s %s %s", type,
                relative(pos.x - origin.x), relative(pos.y - origin.y), relative(pos.z - origin.z), nbt);
    }

    /** 0 이면 "~", 아니면 "~값". */
    private static String relative(double offset) {
        if (Math.abs(offset) < 0.000005) return "~";
        return String.format(Locale.ROOT, "~%.5f", offset);
    }

    /** 좌표 하나를 읽는다. "12.5" 는 절대 값, "~" / "~1.5" 는 0 기준 오프셋이다. ^ (로컬 좌표) 는 지원하지 않는다. */
    static double parseCoord(String token) {
        if (token.startsWith("~")) {
            return token.length() == 1 ? 0.0 : Double.parseDouble(token.substring(1));
        }
        return Double.parseDouble(token);
    }

    /** 태그 하나를 더한 복사본. (그룹을 태그로 내보낼 때 쓴다) */
    EntitySnapshot withExtraTag(String tag) {
        CompoundTag d = data.copy();
        ListTag tags = d.getListOrEmpty("Tags").copy();
        boolean present = false;
        for (int i = 0; i < tags.size(); i++) {
            if (tag.equals(tags.getStringOr(i, ""))) present = true;
        }
        if (!present) tags.add(StringTag.valueOf(tag));
        d.put("Tags", tags);
        return new EntitySnapshot(id, type, pos, yaw, pitch, d);
    }

    /**
     * "summon text_display x y z {nbt}" 한 줄을 읽어 새 UUID 의 모습으로 만든다.
     * 좌표에 ~ 가 있으면 0 을 기준으로 한 오프셋으로 읽는다. (템플릿의 중심이 (0,0,0) 으로 잡힌다)
     * 지원하는 엔티티가 아니거나 형식이 틀리면 empty. 알 수 없는 NBT 키는 버린다. (KEYS 만 가져온다)
     */
    static Optional<EntitySnapshot> fromSummon(String line) {
        String s = line.trim();
        if (!s.startsWith("summon ")) return Optional.empty();
        String[] head = s.split("\\s+", 6);
        if (head.length < 5) return Optional.empty();
        String type = head[1].startsWith("minecraft:") ? head[1].substring("minecraft:".length()) : head[1];
        if (!type.equals("text_display") && !type.equals("block_display") && !type.equals("item_display")) {
            return Optional.empty();
        }
        double x, y, z;
        try {
            x = parseCoord(head[2]);
            y = parseCoord(head[3]);
            z = parseCoord(head[4]);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        CompoundTag nbt = new CompoundTag();
        if (head.length == 6 && !head[5].isBlank()) {
            Optional<Tag> parsed = Draft.parseSnbt(head[5].trim());
            if (parsed.isEmpty() || !(parsed.get() instanceof CompoundTag c)) return Optional.empty();
            nbt = c;
        }
        float yaw = 0f;
        float pitch = 0f;
        ListTag rot = nbt.getListOrEmpty("Rotation");
        if (rot.size() >= 2) {
            if (rot.get(0) instanceof NumericTag a) yaw = a.floatValue();
            if (rot.get(1) instanceof NumericTag b) pitch = b.floatValue();
        }
        CompoundTag data = new CompoundTag();
        for (String key : KEYS) {
            Tag t = nbt.get(key);
            if (t != null) data.put(key, t.copy());
        }
        return Optional.of(new EntitySnapshot(UUID.randomUUID(), type, new Vec3(x, y, z), yaw, pitch, data));
    }

    // ---- 복제 도구용 변환 (배열 / 원형 / 대칭) ----

    private static float num(ListTag list, int i, float fallback) {
        return i < list.size() && list.get(i) instanceof NumericTag n ? n.floatValue() : fallback;
    }

    /** data 의 transformation 을 읽는다. 없는 부분은 항등. */
    private TransformMath.Parts parts() {
        CompoundTag t = data.getCompoundOrEmpty("transformation");
        ListTag tr = t.getListOrEmpty("translation");
        ListTag sc = t.getListOrEmpty("scale");
        ListTag lr = t.getListOrEmpty("left_rotation");
        ListTag rr = t.getListOrEmpty("right_rotation");
        return new TransformMath.Parts(
                new Vector3f(num(tr, 0, 0f), num(tr, 1, 0f), num(tr, 2, 0f)),
                new Quaternionf(num(lr, 0, 0f), num(lr, 1, 0f), num(lr, 2, 0f), num(lr, 3, 1f)),
                new Vector3f(num(sc, 0, 1f), num(sc, 1, 1f), num(sc, 2, 1f)),
                new Quaternionf(num(rr, 0, 0f), num(rr, 1, 0f), num(rr, 2, 0f), num(rr, 3, 1f)));
    }

    private static ListTag floats(float... values) {
        ListTag list = new ListTag();
        for (float v : values) list.add(FloatTag.valueOf(v));
        return list;
    }

    private static CompoundTag partsTag(TransformMath.Parts p) {
        CompoundTag t = new CompoundTag();
        t.put("left_rotation", floats(p.left().x, p.left().y, p.left().z, p.left().w));
        t.put("right_rotation", floats(p.right().x, p.right().y, p.right().z, p.right().w));
        t.put("translation", floats(p.translation().x, p.translation().y, p.translation().z));
        t.put("scale", floats(p.scale().x, p.scale().y, p.scale().z));
        return t;
    }

    /**
     * 월드 회전 worldRot 로 center 둘레를 돌린 복사본(새 UUID). rotateModel 이 false 면 위치만 돌리고 모양은 그대로 둔다.
     */
    EntitySnapshot rotatedAbout(UUID newId, Quaternionf worldRot, Vec3 center, boolean rotateModel) {
        double[] moved = TransformMath.rotatePoint(new double[]{pos.x, pos.y, pos.z},
                new double[]{center.x, center.y, center.z}, worldRot);
        CompoundTag d = data.copy();
        if (rotateModel) {
            TransformMath.Parts np = TransformMath.rotateAbout(parts(), TransformMath.orientation(yaw, pitch), worldRot);
            d.put("transformation", partsTag(np));
        }
        return new EntitySnapshot(newId, type, new Vec3(moved[0], moved[1], moved[2]), yaw, pitch, d);
    }

    /** 월드 축 axis(0=X,1=Y,2=Z) 에 수직인 평면(좌표 plane)에 대한 거울상 복사본(새 UUID). */
    EntitySnapshot mirroredAcross(UUID newId, int axis, double plane) {
        double[] p = {pos.x, pos.y, pos.z};
        p[axis] = TransformMath.mirrorCoord(p[axis], plane);
        CompoundTag d = data.copy();
        TransformMath.Parts np = TransformMath.mirror(parts(), TransformMath.orientation(yaw, pitch), axis);
        d.put("transformation", partsTag(np));
        return new EntitySnapshot(newId, type, new Vec3(p[0], p[1], p[2]), yaw, pitch, d);
    }

    String killCommand() {
        return "kill " + id;
    }

    /**
     * 살아 있는 엔티티를 target 의 모습으로 되돌리는 명령들.
     * other 는 "지금 엔티티의 모습"을 알 때만 넘긴다. 알면 달라진 것만 보내고, 모르면(null) 전부 보낸다.
     * 값은 data modify ... set 으로 통째로 바꾼다. (merge 는 block_state 의 속성처럼 옛 값이 남는다)
     */
    static List<String> restore(EntitySnapshot target, EntitySnapshot other) {
        List<String> out = new ArrayList<>();
        String id = target.id.toString();
        if (other == null || !target.pos.equals(other.pos) || target.yaw != other.yaw || target.pitch != other.pitch) {
            out.add(String.format(Locale.ROOT, "tp %s %.5f %.5f %.5f %.3f %.3f",
                    id, target.pos.x, target.pos.y, target.pos.z, target.yaw, target.pitch));
        }
        for (String key : KEYS) {
            Tag t = target.data.get(key);
            Tag o = other == null ? null : other.data.get(key);
            if (t != null) {
                if (o == null || !t.equals(o)) out.add("data modify entity " + id + " " + key + " set value " + t);
            } else if (o != null) {
                out.add("data remove entity " + id + " " + key);
            }
        }
        return out;
    }
}