package com.dee.client;

import net.minecraft.world.phys.Vec3;

/** 기즈모의 순수 수학. 마인크래프트 상태에 의존하지 않아서 단위 테스트가 쉽다. */
final class GizmoMath {
    private GizmoMath() {}

    /**
     * 26.4 에서 Mth#clamp 가 사라져서 직접 둔다. (Math#clamp 는 min > max 이면 예외를 던지므로 쓰지 않는다)
     * 예전 Mth#clamp(double, double, double) 과 똑같이 동작한다.
     */
    static double clamp(double value, double min, double max) {
        return value < min ? min : Math.min(value, max);
    }

    /** 시선(직선)과 직선 O + t·a 가 가장 가까운 지점의 t. 거의 평행이면 NaN. */
    static double lineParam(GizmoView v, Vec3 o, Vec3 a) {
        Vec3 w0 = o.subtract(v.eye());
        double b = a.dot(v.dir());
        double c = a.dot(w0);
        double e = v.dir().dot(w0);
        double den = 1.0 - b * b;
        if (den < 1e-4) return Double.NaN;
        return (b * e - c) / den;
    }

    /** 시선과 평면(point, normal)의 교점. 평행이거나 뒤쪽이면 null. */
    static Vec3 rayPlane(GizmoView v, Vec3 point, Vec3 normal) {
        double denom = normal.dot(v.dir());
        if (Math.abs(denom) < 1e-4) return null;
        double s = point.subtract(v.eye()).dot(normal) / denom;
        if (s <= 0) return null;
        return v.eye().add(v.dir().scale(s));
    }

    /** 점과 시선 사이 거리. 카메라 뒤면 무한대. */
    static double rayPointDistance(GizmoView v, Vec3 p) {
        Vec3 rel = p.subtract(v.eye());
        double s = rel.dot(v.dir());
        if (s < 0) return Double.MAX_VALUE;
        return rel.subtract(v.dir().scale(s)).length();
    }

    static Vec3[] basis(Vec3 axis) {
        Vec3 h = Math.abs(axis.y) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
        Vec3 u = axis.cross(h).normalize();
        Vec3 w = axis.cross(u).normalize();
        return new Vec3[]{u, w};
    }

    static double angleOf(Vec3 rel, Vec3 axis) {
        Vec3[] b = basis(axis);
        return Math.atan2(rel.dot(b[1]), rel.dot(b[0]));
    }

    static double wrap(double a) {
        while (a > Math.PI) a -= 2 * Math.PI;
        while (a <= -Math.PI) a += 2 * Math.PI;
        return a;
    }

    /** value 를 step 의 배수로 반올림한다. */
    static double snap(double value, double step) {
        return Math.round(value / step) * step;
    }
}
