package com.dee;

import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TransformMathTest {
    private static final double EPS = 1e-4;

    private static TransformMath.Parts sample() {
        return new TransformMath.Parts(
                new Vector3f(0.3f, -0.2f, 0.7f),
                new Quaternionf().rotationXYZ(0.4f, -0.8f, 0.3f),
                new Vector3f(1.5f, 0.5f, 2.0f),
                new Quaternionf().rotationXYZ(-0.2f, 0.1f, 0.9f));
    }

    private static final Vector3f[] LOCAL_POINTS = {
            new Vector3f(0, 0, 0), new Vector3f(1, 0, 0), new Vector3f(0, 1, 0),
            new Vector3f(0, 0, 1), new Vector3f(0.5f, -0.3f, 0.8f)
    };

    private static void assertClose(Vector3d expected, Vector3d actual) {
        assertEquals(expected.x, actual.x, EPS);
        assertEquals(expected.y, actual.y, EPS);
        assertEquals(expected.z, actual.z, EPS);
    }

    @Test
    void identityKeepsPointAtEntityPosition() {
        Vector3d w = TransformMath.worldOf(new double[]{1, 2, 3}, new Quaternionf(), TransformMath.Parts.identity(), new Vector3f());
        assertClose(new Vector3d(1, 2, 3), w);
    }

    @Test
    void rotateAboutMatchesRotatingEveryWorldPoint() {
        double[] pos = {4.0, 65.0, -3.5};
        double[] center = {2.0, 64.0, -1.0};
        Quaternionf o = TransformMath.orientation(35f, -20f);
        Quaternionf r = new Quaternionf().rotationAxis((float) Math.toRadians(70), 0.3f, 0.9f, -0.2f).normalize();
        TransformMath.Parts before = sample();
        TransformMath.Parts after = TransformMath.rotateAbout(before, o, r);
        double[] newPos = TransformMath.rotatePoint(pos, center, r);

        for (Vector3f q : LOCAL_POINTS) {
            Vector3d w0 = TransformMath.worldOf(pos, o, before, q);
            double[] expected = TransformMath.rotatePoint(new double[]{w0.x, w0.y, w0.z}, center, r);
            Vector3d w1 = TransformMath.worldOf(newPos, o, after, q);
            assertClose(new Vector3d(expected[0], expected[1], expected[2]), w1);
        }
    }

    @Test
    void mirrorReflectsEveryWorldPointAcrossThePlane() {
        double[] pos = {4.0, 65.0, -3.5};
        double plane = 1.25;
        Quaternionf o = TransformMath.orientation(35f, -20f);
        TransformMath.Parts before = sample();
        for (int axis = 0; axis < 3; axis++) {
            TransformMath.Parts after = TransformMath.mirror(before, o, axis);
            double[] newPos = pos.clone();
            newPos[axis] = TransformMath.mirrorCoord(pos[axis], plane);
            for (Vector3f q : LOCAL_POINTS) {
                Vector3d w0 = TransformMath.worldOf(pos, o, before, q);
                Vector3d expected = new Vector3d(w0);
                double[] e = {expected.x, expected.y, expected.z};
                e[axis] = TransformMath.mirrorCoord(e[axis], plane);
                Vector3d w1 = TransformMath.worldOf(newPos, o, after, q);
                assertClose(new Vector3d(e[0], e[1], e[2]), w1);
            }
        }
    }

    @Test
    void mirrorTwiceRestoresTheOriginal() {
        Quaternionf o = TransformMath.orientation(10f, 5f);
        TransformMath.Parts before = sample();
        TransformMath.Parts twice = TransformMath.mirror(TransformMath.mirror(before, o, 0), o, 0);
        double[] pos = {1, 2, 3};
        for (Vector3f q : LOCAL_POINTS) {
            assertClose(TransformMath.worldOf(pos, o, before, q), TransformMath.worldOf(pos, o, twice, q));
        }
    }
}
