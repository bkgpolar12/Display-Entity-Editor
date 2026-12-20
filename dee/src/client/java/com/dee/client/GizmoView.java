package com.dee.client;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Method;

/**
 * 기즈모가 쓰는 카메라 정보와 화면 투영. 시선(eye, dir)과 화면 기준축(right, up), 세로 FOV 의 tan 값, GUI 크기를 담는다.
 */
record GizmoView(Vec3 eye, Vec3 dir, Vec3 right, Vec3 up, double tanHalf, int w, int h) {
    /** 이 거리(블록)보다 가까운 점은 화면에 그리지 않는다. */
    static final double NEAR = 0.05;

    static GizmoView of(Minecraft client, Player player, float partial) {
        Vec3 eye = player.getEyePosition(partial);
        Vec3 dir = player.getViewVector(partial).normalize();
        double yaw = Math.toRadians(player.getViewYRot(partial));
        Vec3 right = new Vec3(-Math.cos(yaw), 0, -Math.sin(yaw));
        Vec3 up = right.cross(dir);
        // 게임이 지금 실제로 그리는 세로 FOV. 비행/달리기/속도 효과로 설정값보다 넓어지므로 설정값만 쓰면 윤곽선·핸들이 어긋난다.
        double fov = renderedFov(client, player, partial);
        int w = client.getWindow().getGuiScaledWidth();
        int h = client.getWindow().getGuiScaledHeight();
        return new GizmoView(eye, dir, right, up, Math.tan(Math.toRadians(fov) / 2.0), w, h);
    }

    // ---- 실제 FOV ----
    // 마인크래프트 버전마다 FOV 계산 메서드의 모양이 달라서, 이름으로 찾아 부르고 안 되면 다음 방법 -> 설정값 순으로 물러난다.

    private static boolean fovLookupDone;
    private static Method fovMethod;      // GameRenderer#getFov(Camera, float, boolean)
    private static Method cameraGetter;   // GameRenderer 에서 Camera 를 돌려주는 인자 없는 메서드
    private static boolean fovMethodBroken;
    private static Method modifierMethod; // Player#getFieldOfViewModifier(...)
    private static boolean modifierLookupDone;
    private static boolean modifierBroken;

    static double renderedFov(Minecraft client, Player player, float partial) {
        double setting = client.options.fov().get();
        double viaRenderer = fovFromRenderer(client, partial);
        if (!Double.isNaN(viaRenderer)) return viaRenderer;
        double modifier = fovModifierOf(client, player);
        return Double.isNaN(modifier) ? setting : Mth.clamp(setting * modifier, 1.0, 170.0);
    }

    /** 1순위: 게임 렌더러가 쓰는 FOV 를 그대로 가져온다. 실패하면 NaN. */
    private static double fovFromRenderer(Minecraft client, float partial) {
        if (fovMethodBroken) return Double.NaN;
        try {
            Object renderer = client.gameRenderer;
            if (renderer == null) return Double.NaN;
            if (!fovLookupDone) {
                fovLookupDone = true;
                for (Class<?> c = renderer.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        Class<?>[] p = m.getParameterTypes();
                        if (fovMethod == null && m.getName().equals("getFov") && p.length == 3
                                && p[0].getSimpleName().equals("Camera") && p[1] == float.class && p[2] == boolean.class
                                && Number.class.isAssignableFrom(wrap(m.getReturnType()))) {
                            fovMethod = m;
                        }
                        if (cameraGetter == null && p.length == 0 && m.getReturnType().getSimpleName().equals("Camera")) {
                            cameraGetter = m;
                        }
                    }
                }
                if (fovMethod != null) fovMethod.setAccessible(true);
                if (cameraGetter != null) cameraGetter.setAccessible(true);
            }
            if (fovMethod == null || cameraGetter == null) {
                fovMethodBroken = true;
                return Double.NaN;
            }
            Object camera = cameraGetter.invoke(renderer);
            if (camera == null) return Double.NaN;
            double fov = ((Number) fovMethod.invoke(renderer, camera, partial, true)).doubleValue();
            return fov >= 1.0 && fov <= 170.0 ? fov : Double.NaN; // 말이 안 되는 값이면 쓰지 않는다
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            fovMethodBroken = true;
            return Double.NaN;
        }
    }

    /** 2순위: 플레이어의 FOV 배율(비행 1.1배, 이동 속도 등) × "FOV 효과" 설정. 실패하면 NaN. */
    private static double fovModifierOf(Minecraft client, Player player) {
        if (modifierBroken) return Double.NaN;
        try {
            if (!modifierLookupDone) {
                modifierLookupDone = true;
                for (Class<?> c = player.getClass(); c != null && c != Object.class && modifierMethod == null; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        if (!m.getName().equals("getFieldOfViewModifier")) continue;
                        Class<?>[] p = m.getParameterTypes();
                        boolean twoArgs = p.length == 2 && p[0] == boolean.class && p[1] == float.class;
                        if (twoArgs || p.length == 0) {
                            modifierMethod = m;
                            if (twoArgs) break;
                        }
                    }
                }
                if (modifierMethod != null) modifierMethod.setAccessible(true);
            }
            if (modifierMethod == null) {
                modifierBroken = true;
                return Double.NaN;
            }
            Object result = modifierMethod.getParameterCount() == 0
                    ? modifierMethod.invoke(player)
                    : modifierMethod.invoke(player, true, client.options.fovEffectScale().get().floatValue());
            double mod = ((Number) result).doubleValue();
            return mod > 0.05 && mod < 5.0 ? mod : Double.NaN;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            modifierBroken = true;
            return Double.NaN;
        }
    }

    private static Class<?> wrap(Class<?> c) {
        if (c == float.class) return Float.class;
        if (c == double.class) return Double.class;
        if (c == int.class) return Integer.class;
        return c;
    }

    /** 화면 좌표 {x, y}. 카메라 뒤면 null. */
    double[] project(Vec3 p) {
        Vec3 rel = p.subtract(eye);
        double z = rel.dot(dir);
        if (z < NEAR) return null;
        double k = (h / 2.0) / (z * tanHalf);
        return new double[]{w / 2.0 + rel.dot(right) * k, h / 2.0 - rel.dot(up) * k};
    }

    double depth(Vec3 p) {
        return p.subtract(eye).dot(dir);
    }
}
