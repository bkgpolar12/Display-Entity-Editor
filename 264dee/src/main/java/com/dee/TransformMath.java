package com.dee;

import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * 디스플레이 변환 수학. JOML 만 쓰는 순수 계산이라 마인크래프트 없이 단위 테스트할 수 있다.
 *
 * 디스플레이는 엔티티 위치 pos 에서 다음 순서로 변환되어 그려진다:
 *   world = pos + O · ( T + L · ( S · ( R · local ) ) )
 * O = 엔티티 방향(yaw/pitch), T = translation, L = left_rotation, S = scale, R = right_rotation.
 */
public final class TransformMath {
    private TransformMath() {}

    private static final float DEG = (float) (Math.PI / 180.0);

    /** transformation 의 네 부분. */
    public record Parts(Vector3f translation, Quaternionf left, Vector3f scale, Quaternionf right) {
        public Parts copy() {
            return new Parts(new Vector3f(translation), new Quaternionf(left), new Vector3f(scale), new Quaternionf(right));
        }

        public static Parts identity() {
            return new Parts(new Vector3f(), new Quaternionf(), new Vector3f(1f, 1f, 1f), new Quaternionf());
        }
    }

    /** 엔티티 방향 O. (바닐라 fixed 빌보드와 같은 식) */
    public static Quaternionf orientation(float yawDeg, float pitchDeg) {
        return new Quaternionf().rotationYXZ(-yawDeg * DEG, pitchDeg * DEG, 0f);
    }

    /** 모델 안의 한 점이 월드에서 놓이는 곳. */
    public static Vector3d worldOf(double[] pos, Quaternionf orientation, Parts p, Vector3f local) {
        Vector3f v = p.right().transform(new Vector3f(local), new Vector3f());
        v.mul(p.scale());
        p.left().transform(v);
        v.add(p.translation());
        orientation.transform(v);
        return new Vector3d(pos[0] + v.x, pos[1] + v.y, pos[2] + v.z);
    }

    /** 점 p 를 중심 c 기준으로 world 회전 r 만큼 돌린 위치. */
    public static double[] rotatePoint(double[] p, double[] c, Quaternionf r) {
        Vector3f rel = new Vector3f((float) (p[0] - c[0]), (float) (p[1] - c[1]), (float) (p[2] - c[2]));
        r.transform(rel);
        return new double[]{c[0] + rel.x, c[1] + rel.y, c[2] + rel.z};
    }

    /**
     * 월드 회전 r 로 디스플레이 전체를 돌릴 때의 새 변환. (엔티티 위치는 rotatePoint 로 따로 옮긴다)
     * 엔티티 방향은 그대로 두려고 O^-1 · r · O 를 translation 과 left_rotation 에 곱한다.
     */
    public static Parts rotateAbout(Parts p, Quaternionf orientation, Quaternionf worldRot) {
        Quaternionf d = new Quaternionf(orientation).conjugate().mul(worldRot).mul(orientation);
        Parts out = p.copy();
        d.transform(out.translation());
        out.left().set(new Quaternionf(d).mul(p.left()));
        return out;
    }

    /**
     * 월드 축 axis(0=X, 1=Y, 2=Z) 에 수직인 평면에 대한 거울상의 새 변환. (엔티티 위치는 mirrorCoord 로 따로 옮긴다)
     * 반사 P = -(n 둘레 180° 회전) 이므로 left_rotation 에 그 회전을 곱하고 scale 을 모두 음수로 바꾼다.
     * n 은 평면 법선을 엔티티 기준으로 옮긴 벡터다.
     */
    public static Parts mirror(Parts p, Quaternionf orientation, int axis) {
        Vector3f n = new Vector3f(axis == 0 ? 1f : 0f, axis == 1 ? 1f : 0f, axis == 2 ? 1f : 0f);
        new Quaternionf(orientation).conjugate().transform(n);
        n.normalize();
        float dot = new Vector3f(p.translation()).dot(n);
        Parts out = p.copy();
        // translation: P·T = T - 2(n·T)n
        out.translation().sub(new Vector3f(n).mul(2f * dot));
        Quaternionf half = new Quaternionf().rotationAxis((float) Math.PI, n.x, n.y, n.z);
        out.left().set(new Quaternionf(half).mul(p.left()));
        out.scale().negate();
        return out;
    }

    /** 평면 좌표 plane 에 대해 v 의 거울상. */
    public static double mirrorCoord(double v, double plane) {
        return 2.0 * plane - v;
    }
}
