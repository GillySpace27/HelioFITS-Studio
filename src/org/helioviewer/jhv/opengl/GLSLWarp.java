package org.helioviewer.jhv.opengl;

import java.nio.FloatBuffer;

import org.helioviewer.jhv.display.MapScale;

/**
 * The warp parameters the overlay vertex shaders read.
 *
 * <p>One uniform block, uploaded once per frame, shared by every shader that draws world-space
 * geometry (line, point, shape). That is what lets a single {@code warpWorld()} in
 * {@code warpCommon.vert} cover point clouds, PFSS field lines, the grid, FOV boxes and
 * annotations at once, rather than teaching each layer about the warp.
 *
 * <p>Disabled means {@code enabled = 0}, and the shader returns the vertex untouched. Every
 * projection except Helioradial leaves it that way, as does the miniview, which is meant to stay
 * an undistorted context view even while the main scene is warped.
 */
public final class GLSLWarp {

    private static final UniformBufferObject warpBuffer = new UniformBufferObject(UniformBlockLayout.WARP, GL.STREAM_DRAW);

    static void init() {
        warpBuffer.init();
        warpBuffer.bind();
        disable(); // a sane block before any frame has been drawn
    }

    static void dispose() {
        warpBuffer.dispose();
    }

    static void setupBlock(int programID) {
        GLSLShader.setupUniformBlock(programID, UniformBlockLayout.WARP);
    }

    /**
     * Warp overlays with exactly the mapping the imagery uses.
     *
     * <p>Takes the outer radius from the scale rather than as a separate argument. Passing it
     * in was how the overlays and the imagery came to disagree: the imagery normalized over the
     * full loaded field while the overlays were handed the crop, so the grid sat at a
     * different radius from the picture.
     */
    public static void enable(MapScale scale) {
        upload((float) scale.warpLambda(), (float) scale.warpLimb(), (float) scale.warpOuterRadius(), 1);
    }

    /** Pass overlay geometry through untouched. */
    public static void disable() {
        upload(1, 0, 1, 0);
    }

    private static void upload(float lambda, float limb, float outerRadius, float enabled) {
        FloatBuffer values = warpBuffer.begin();
        values.put(lambda).put(limb).put(outerRadius).put(enabled);
        warpBuffer.uploadIfChanged();
    }

    private GLSLWarp() {}

}
