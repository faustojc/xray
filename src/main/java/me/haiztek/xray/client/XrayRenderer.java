package me.haiztek.xray.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import me.haiztek.xray.config.XrayConfig;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.model.data.ModelData;
import org.joml.Matrix4f;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * Renders scan results as a world-anchored overlay drawn without depth testing.
 * <p>
 * Geometry is baked into a {@link VertexBuffer} relative to {@code buildOrigin} and only
 * rebuilt (rate-limited) when scan results change, the camera moves far enough for the
 * depth sort to go stale, or models are re-baked. Per frame this costs a single draw call.
 * <p>
 * Without a shader pack, rendering happens at {@code AFTER_LEVEL} with explicit matrices:
 * the event's pose stack carries no camera rotation there, so the view matrix is rebuilt
 * from the camera angles (same rotation order GameRenderer uses). AFTER_LEVEL always
 * targets the main framebuffer, which keeps the overlay correct under Fabulous graphics,
 * and vanilla has already disabled fog by then so highlights are never fog-culled.
 * <p>
 * With a shader pack active (Iris/Oculus, OptiFine — see {@link ShaderPackCompat}),
 * AFTER_LEVEL runs after the pack's final composite and the pack has re-pointed the core
 * shaders at its own buffers, so drawing there is invisible or corrupted. The overlay is
 * drawn at {@code AFTER_PARTICLES} instead — dispatched directly from
 * {@code renderLevel} (block-layer stages never fire while LevelRendererMixin cancels
 * renderChunkLayer), where the event pose stack does carry the camera rotation — so the
 * geometry flows through the pack's pipeline like regular world geometry and pack
 * features (highlight recoloring, lighting) apply to it.
 */
public final class XrayRenderer extends RenderType {
    private static final RenderType XRAY_BLOCKS = create(
            "xray_blocks",
            DefaultVertexFormat.BLOCK,
            VertexFormat.Mode.QUADS,
            MEDIUM_BUFFER_SIZE,
            false,
            false,
            CompositeState.builder()
                          .setShaderState(RENDERTYPE_CUTOUT_SHADER)
                          .setTextureState(new TextureStateShard(InventoryMenu.BLOCK_ATLAS, false, true))
                          .setTransparencyState(NO_TRANSPARENCY)
                          .setDepthTestState(NO_DEPTH_TEST)
                          .setLightmapState(LIGHTMAP)
                          .setOverlayState(OVERLAY)
                          .setWriteMaskState(COLOR_WRITE)
                          .createCompositeState(false)
    );

    // Vanilla's lines type outputs to the item-entity target (wrong framebuffer at
    // AFTER_LEVEL under Fabulous), so the outline uses its own type: same lines shader —
    // shader packs restyle it like the vanilla block highlight — but main target and no
    // depth test so it stays visible on top of the overlay quads.
    private static final RenderType XRAY_LINES = create(
            "xray_lines",
            DefaultVertexFormat.POSITION_COLOR_NORMAL,
            VertexFormat.Mode.LINES,
            MEDIUM_BUFFER_SIZE,
            false,
            false,
            CompositeState.builder()
                          .setShaderState(RENDERTYPE_LINES_SHADER)
                          .setLineState(new LineStateShard(OptionalDouble.empty()))
                          .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                          .setDepthTestState(NO_DEPTH_TEST)
                          .setWriteMaskState(COLOR_WRITE)
                          .setCullState(NO_CULL)
                          .createCompositeState(false)
    );

    private static final double REBUILD_MOVE_DISTANCE_SQUARED = 8.0 * 8.0;
    private static final long REBUILD_INTERVAL_MS = 250;
    private static final long NO_DESTROY_POS = Long.MIN_VALUE;

    private static final Direction[] DIRECTIONS = Direction.values();
    private static final Map<BlockState, ModelGeometry> MODEL_CACHE = new HashMap<>();
    private static final LongArrayList VISIBLE_POSITIONS = new LongArrayList();
    private static final BlockPos.MutableBlockPos NEIGHBOR_POS = new BlockPos.MutableBlockPos();
    private static final BufferBuilder BUILDER = new BufferBuilder(256 * 1024);
    private static final float[] DOWN_FACE = {0, 0, 1, 1, 0, 1, 1, 0, 0, 0, 0, 0};
    private static final float[] UP_FACE = {0, 1, 0, 1, 1, 0, 1, 1, 1, 0, 1, 1};
    private static final float[] NORTH_FACE = {1, 0, 0, 1, 1, 0, 0, 1, 0, 0, 0, 0};
    private static final float[] SOUTH_FACE = {0, 0, 1, 0, 1, 1, 1, 1, 1, 1, 0, 1};
    private static final float[] WEST_FACE = {0, 0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1};
    private static final float[] EAST_FACE = {1, 0, 1, 1, 1, 1, 1, 1, 0, 1, 0, 0};

    private static VertexBuffer vertexBuffer;
    private static VertexBuffer outlineBuffer;
    private static boolean bufferEmpty = true;
    private static boolean geometryDirty = true;
    private static Vec3 buildOrigin = Vec3.ZERO;
    private static int builtResultsRevision = -1;
    private static long builtDestroyPos = NO_DESTROY_POS;
    private static int builtDestroyStage = -1;
    private static long lastBuildMillis;

    private XrayRenderer(
            String name,
            VertexFormat format,
            VertexFormat.Mode mode,
            int bufferSize,
            boolean affectsCrumbling,
            boolean sortOnUpload,
            Runnable setupState,
            Runnable clearState
    ) {
        super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setupState, clearState);
    }

    public static void render(RenderLevelStageEvent event) {
        if (!XrayConfig.ENABLED.get()) {
            return;
        }

        // AFTER_PARTICLES, not a block-layer stage: Forge dispatches the block-layer
        // stages (AFTER_TRANSLUCENT_BLOCKS, ...) from inside renderChunkLayer, which
        // LevelRendererMixin cancels while xray hides the terrain — those events never
        // fire. AFTER_PARTICLES is dispatched directly from renderLevel.
        boolean shaderPack = ShaderPackCompat.shaderPackInUse();
        RenderLevelStageEvent.Stage requiredStage = shaderPack
                ? RenderLevelStageEvent.Stage.AFTER_PARTICLES
                : RenderLevelStageEvent.Stage.AFTER_LEVEL;
        if (event.getStage() != requiredStage || ShaderPackCompat.renderingShadowPass()) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }

        Camera camera = event.getCamera();
        Vec3 cameraPosition = camera.getPosition();
        long now = Util.getMillis();

        long destroyPos = NO_DESTROY_POS;
        int destroyStage = minecraft.gameMode == null ? -1 : minecraft.gameMode.getDestroyStage();
        if (destroyStage >= 0
                && minecraft.hitResult instanceof BlockHitResult hit
                && minecraft.hitResult.getType() == HitResult.Type.BLOCK) {
            destroyPos = hit.getBlockPos().asLong();
            destroyStage = Math.min(destroyStage, ModelBakery.DESTROY_STAGE_COUNT - 1);
        } else {
            destroyStage = -1;
        }

        boolean stale = geometryDirty
                || builtResultsRevision != XrayScanner.INSTANCE.resultsRevision()
                || destroyPos != builtDestroyPos
                || destroyStage != builtDestroyStage
                || cameraPosition.distanceToSqr(buildOrigin) > REBUILD_MOVE_DISTANCE_SQUARED;
        if (stale && now - lastBuildMillis >= REBUILD_INTERVAL_MS) {
            lastBuildMillis = now;
            rebuild(minecraft, cameraPosition, destroyPos, destroyStage);
        }

        // Base view matrix: the AFTER_LEVEL pose stack has no camera rotation, so it is
        // rebuilt the way GameRenderer does (pitch, then yaw); the in-level stage already
        // carries the rotated pose.
        Matrix4f viewMatrix = shaderPack
                ? new Matrix4f(event.getPoseStack().last().pose())
                : new Matrix4f()
                        .rotateX((float) Math.toRadians(camera.getXRot()))
                        .rotateY((float) Math.toRadians(camera.getYRot() + 180.0F));

        // Inside renderLevel fog is still active and would swallow distant highlights;
        // AFTER_LEVEL runs after vanilla's setupNoFog and needs nothing.
        float fogStart = RenderSystem.getShaderFogStart();
        if (shaderPack) {
            RenderSystem.setShaderFogStart(Float.MAX_VALUE);
        }

        if (!bufferEmpty && vertexBuffer != null) {
            Matrix4f modelView = new Matrix4f(viewMatrix).translate(
                    (float) (buildOrigin.x - cameraPosition.x),
                    (float) (buildOrigin.y - cameraPosition.y),
                    (float) (buildOrigin.z - cameraPosition.z)
            );

            XRAY_BLOCKS.setupRenderState();
            // The render type's shader is only active after setupRenderState; fetching it
            // earlier would draw with whatever shader the previous stage left bound.
            ShaderInstance shader = RenderSystem.getShader();
            if (shader != null) {
                if (shader.CHUNK_OFFSET != null) {
                    shader.CHUNK_OFFSET.set(0.0F, 0.0F, 0.0F);
                }
                vertexBuffer.bind();
                vertexBuffer.drawWithShader(modelView, event.getProjectionMatrix(), shader);
                VertexBuffer.unbind();
            }
            XRAY_BLOCKS.clearRenderState();
        }

        renderTargetOutline(minecraft, camera, viewMatrix, event.getProjectionMatrix(), cameraPosition);

        if (shaderPack) {
            RenderSystem.setShaderFogStart(fogStart);
        }
    }

    public static void clearModelCache() {
        MODEL_CACHE.clear();
        geometryDirty = true;
    }

    /**
     * Vanilla's hit outline is suppressed while xray is active (LevelRendererMixin — the
     * overlay would overdraw it anyway), so the outline for the targeted block is redrawn
     * here on top of the overlay. Every block gets one, not just highlighted targets:
     * terrain is invisible but still solid, and the outline tells the player what they
     * are facing (matches mods like Jade that show the looked-at block's name).
     */
    private static void renderTargetOutline(
            Minecraft minecraft,
            Camera camera,
            Matrix4f viewMatrix,
            Matrix4f projectionMatrix,
            Vec3 cameraPosition
    ) {
        if (!(minecraft.hitResult instanceof BlockHitResult hit)
                || minecraft.hitResult.getType() != HitResult.Type.BLOCK) {
            return;
        }

        BlockPos targetPos = hit.getBlockPos();
        BlockState state = minecraft.level.getBlockState(targetPos);
        if (state.isAir() || !minecraft.level.getWorldBorder().isWithinBounds(targetPos)) {
            return;
        }

        VoxelShape shape = state.getShape(minecraft.level, targetPos, CollisionContext.of(camera.getEntity()));
        if (shape.isEmpty()) {
            return;
        }

        float offsetX = (float) (targetPos.getX() - cameraPosition.x);
        float offsetY = (float) (targetPos.getY() - cameraPosition.y);
        float offsetZ = (float) (targetPos.getZ() - cameraPosition.z);

        BUILDER.begin(VertexFormat.Mode.LINES, DefaultVertexFormat.POSITION_COLOR_NORMAL);
        shape.forAllEdges((x0, y0, z0, x1, y1, z1) -> {
            float edgeX = (float) (x1 - x0);
            float edgeY = (float) (y1 - y0);
            float edgeZ = (float) (z1 - z0);
            float length = (float) Math.sqrt(edgeX * edgeX + edgeY * edgeY + edgeZ * edgeZ);
            edgeX /= length;
            edgeY /= length;
            edgeZ /= length;
            BUILDER.vertex((float) x0 + offsetX, (float) y0 + offsetY, (float) z0 + offsetZ)
                   .color(0, 0, 0, 102)
                   .normal(edgeX, edgeY, edgeZ)
                   .endVertex();
            BUILDER.vertex((float) x1 + offsetX, (float) y1 + offsetY, (float) z1 + offsetZ)
                   .color(0, 0, 0, 102)
                   .normal(edgeX, edgeY, edgeZ)
                   .endVertex();
        });

        BufferBuilder.RenderedBuffer rendered = BUILDER.endOrDiscardIfEmpty();
        if (rendered == null) {
            return;
        }

        if (outlineBuffer == null) {
            outlineBuffer = new VertexBuffer(VertexBuffer.Usage.DYNAMIC);
        }
        outlineBuffer.bind();
        outlineBuffer.upload(rendered);

        XRAY_LINES.setupRenderState();
        ShaderInstance shader = RenderSystem.getShader();
        if (shader != null) {
            outlineBuffer.drawWithShader(new Matrix4f(viewMatrix), projectionMatrix, shader);
        }
        VertexBuffer.unbind();
        XRAY_LINES.clearRenderState();
    }

    private static void rebuild(Minecraft minecraft, Vec3 cameraPosition, long destroyPos, int destroyStage) {
        geometryDirty = false;
        builtResultsRevision = XrayScanner.INSTANCE.resultsRevision();
        builtDestroyPos = destroyPos;
        builtDestroyStage = destroyStage;
        buildOrigin = cameraPosition;

        double distanceSquared = (double) XrayConfig.DISTANCE.get() * XrayConfig.DISTANCE.get();
        LongArrayList visible = collectVisible(cameraPosition, distanceSquared);

        // Back-to-front: with depth testing off, draw order decides which highlight wins.
        // Ties broken by position so equal-distance neighbors keep a stable order across
        // rebuilds instead of flickering.
        visible.sort((left, right) -> {
            int byDistance = Double.compare(
                    distanceSquared(right, cameraPosition),
                    distanceSquared(left, cameraPosition)
            );
            return byDistance != 0 ? byDistance : Long.compare(left, right);
        });

        BUILDER.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);
        PoseStack poseStack = new PoseStack();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int index = 0; index < visible.size(); index++) {
            long packedPos = visible.getLong(index);
            int x = BlockPos.getX(packedPos);
            int y = BlockPos.getY(packedPos);
            int z = BlockPos.getZ(packedPos);
            pos.set(x, y, z);
            BlockState state = minecraft.level.getBlockState(pos);
            if (!TargetCatalog.isEnabled(state)) {
                continue;
            }

            poseStack.pushPose();
            poseStack.translate(x - buildOrigin.x, y - buildOrigin.y, z - buildOrigin.z);
            buildState(minecraft, poseStack.last(), BUILDER, state, pos, packedPos);
            poseStack.popPose();
        }

        buildDestroyProgress(minecraft, poseStack, pos, destroyPos, destroyStage);

        BufferBuilder.RenderedBuffer rendered = BUILDER.endOrDiscardIfEmpty();
        if (rendered == null) {
            bufferEmpty = true;
            return;
        }

        if (vertexBuffer == null) {
            vertexBuffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
        }
        vertexBuffer.bind();
        vertexBuffer.upload(rendered);
        VertexBuffer.unbind();
        bufferEmpty = false;
    }

    /**
     * The overlay draws over vanilla's crumbling indicator (depth testing is off), so the
     * break progress is re-drawn here on top of the mined block's highlight. Emitted last:
     * with no depth test, later quads win.
     */
    private static void buildDestroyProgress(
            Minecraft minecraft,
            PoseStack poseStack,
            BlockPos.MutableBlockPos pos,
            long destroyPos,
            int destroyStage
    ) {
        if (destroyPos == NO_DESTROY_POS || destroyStage < 0) {
            return;
        }

        int x = BlockPos.getX(destroyPos);
        int y = BlockPos.getY(destroyPos);
        int z = BlockPos.getZ(destroyPos);
        pos.set(x, y, z);
        if (!TargetCatalog.isEnabled(minecraft.level.getBlockState(pos))) {
            return;
        }

        TextureAtlasSprite sprite = minecraft.getTextureAtlas(InventoryMenu.BLOCK_ATLAS)
                                             .apply(ModelBakery.DESTROY_STAGES.get(destroyStage));

        poseStack.pushPose();
        poseStack.translate(x - buildOrigin.x + 0.5, y - buildOrigin.y + 0.5, z - buildOrigin.z + 0.5);
        poseStack.scale(1.004F, 1.004F, 1.004F);
        poseStack.translate(-0.5F, -0.5F, -0.5F);
        for (Direction direction : DIRECTIONS) {
            buildFallbackFace(poseStack.last(), BUILDER, sprite, direction);
        }
        poseStack.popPose();
    }

    private static LongArrayList collectVisible(Vec3 camera, double maxDistanceSquared) {
        LongArrayList visible = VISIBLE_POSITIONS;
        visible.clear();
        for (LongArrayList chunkResults : XrayScanner.INSTANCE.resultChunks()) {
            for (int index = 0; index < chunkResults.size(); index++) {
                long packedPos = chunkResults.getLong(index);
                if (distanceSquared(packedPos, camera) <= maxDistanceSquared) {
                    visible.add(packedPos);
                }
            }
        }
        return visible;
    }

    private static double distanceSquared(long packedPos, Vec3 camera) {
        double x = BlockPos.getX(packedPos) + 0.5 - camera.x;
        double y = BlockPos.getY(packedPos) + 0.5 - camera.y;
        double z = BlockPos.getZ(packedPos) + 0.5 - camera.z;
        return x * x + y * y + z * z;
    }

    /**
     * A face butting against another highlighted occluding block is interior geometry:
     * with depth testing off it bleeds through the shared front faces whenever the
     * back-to-front sort goes stale between rebuilds, which reads as the block turning
     * transparent at the seam. Cull it like vanilla culls faces between opaque neighbors.
     * <p>
     * Decided from the live block state, not from scan results: results land one chunk
     * column at a time, so a set-based check flashes seam faces at chunk borders while a
     * neighboring column is still waiting on its scan. A culled face against a
     * not-yet-scanned (or out-of-range) neighbor only leaves a gap on the far side of the
     * pair, which backface culling hides anyway.
     */
    private static boolean isFaceHidden(Minecraft minecraft, long packedPos, Direction direction) {
        long neighborPos = BlockPos.offset(packedPos, direction);
        NEIGHBOR_POS.set(BlockPos.getX(neighborPos), BlockPos.getY(neighborPos), BlockPos.getZ(neighborPos));
        BlockState neighborState = minecraft.level.getBlockState(NEIGHBOR_POS);
        return neighborState.canOcclude() && TargetCatalog.isEnabled(neighborState);
    }

    private static void buildState(
            Minecraft minecraft,
            PoseStack.Pose pose,
            VertexConsumer consumer,
            BlockState state,
            BlockPos pos,
            long packedPos
    ) {
        ModelGeometry geometry = MODEL_CACHE.computeIfAbsent(state, XrayRenderer::createGeometry);

        if (!geometry.hasQuads()) {
            for (Direction direction : DIRECTIONS) {
                if (!isFaceHidden(minecraft, packedPos, direction)) {
                    buildFallbackFace(pose, consumer, geometry.particle(), direction);
                }
            }
            return;
        }

        // All non-hidden faces are baked; backface culling leaves only the camera-facing
        // ones visible.
        for (Direction direction : DIRECTIONS) {
            if (!isFaceHidden(minecraft, packedPos, direction)) {
                buildQuads(minecraft, pose, consumer, state, pos, geometry.faces().get(direction));
            }
        }
        for (BakedQuad quad : geometry.unculled()) {
            buildQuad(minecraft, pose, consumer, state, pos, quad);
        }
    }

    private static void buildQuads(
            Minecraft minecraft,
            PoseStack.Pose pose,
            VertexConsumer consumer,
            BlockState state,
            BlockPos pos,
            List<BakedQuad> quads
    ) {
        for (BakedQuad quad : quads) {
            buildQuad(minecraft, pose, consumer, state, pos, quad);
        }
    }

    private static void buildQuad(
            Minecraft minecraft,
            PoseStack.Pose pose,
            VertexConsumer consumer,
            BlockState state,
            BlockPos pos,
            BakedQuad quad
    ) {
        int color = quad.isTinted()
                ? minecraft.getBlockColors().getColor(state, minecraft.level, pos, quad.getTintIndex())
                : 0xFFFFFF;
        if (color == -1) {
            color = 0xFFFFFF;
        }

        float red = (color >> 16 & 255) / 255.0F;
        float green = (color >> 8 & 255) / 255.0F;
        float blue = (color & 255) / 255.0F;
        consumer.putBulkData(pose, quad, red, green, blue, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
    }

    private static ModelGeometry createGeometry(BlockState state) {
        BakedModel model = Minecraft.getInstance().getBlockRenderer().getBlockModel(state);
        EnumMap<Direction, List<BakedQuad>> faces = new EnumMap<>(Direction.class);
        RandomSource random = RandomSource.create(42L);

        boolean hasQuads = false;
        for (Direction direction : DIRECTIONS) {
            random.setSeed(42L);
            List<BakedQuad> quads = List.copyOf(model.getQuads(state, direction, random, ModelData.EMPTY, null));
            hasQuads |= !quads.isEmpty();
            faces.put(direction, quads);
        }

        random.setSeed(42L);
        List<BakedQuad> unculled = List.copyOf(model.getQuads(state, null, random, ModelData.EMPTY, null));
        hasQuads |= !unculled.isEmpty();
        return new ModelGeometry(faces, unculled, model.getParticleIcon(ModelData.EMPTY), hasQuads);
    }

    private static void buildFallbackFace(
            PoseStack.Pose pose,
            VertexConsumer consumer,
            TextureAtlasSprite sprite,
            Direction direction
    ) {
        float[] vertices = switch (direction) {
            case DOWN -> DOWN_FACE;
            case UP -> UP_FACE;
            case NORTH -> NORTH_FACE;
            case SOUTH -> SOUTH_FACE;
            case WEST -> WEST_FACE;
            case EAST -> EAST_FACE;
        };
        float minU = sprite.getU0();
        float maxU = sprite.getU1();
        float minV = sprite.getV0();
        float maxV = sprite.getV1();

        // Reverse order: the arrays are wound for inside viewing, culling needs outside-facing.
        for (int vertex = 3; vertex >= 0; vertex--) {
            float u = vertex < 2 ? minU : maxU;
            float v = vertex == 0 || vertex == 3 ? maxV : minV;
            int offset = vertex * 3;
            consumer.vertex(pose.pose(), vertices[offset], vertices[offset + 1], vertices[offset + 2])
                    .color(255, 255, 255, 255)
                    .uv(u, v)
                    .overlayCoords(OverlayTexture.NO_OVERLAY)
                    .uv2(LightTexture.FULL_BRIGHT)
                    .normal(pose.normal(), direction.getStepX(), direction.getStepY(), direction.getStepZ())
                    .endVertex();
        }
    }

    private record ModelGeometry(
            EnumMap<Direction, List<BakedQuad>> faces,
            List<BakedQuad> unculled,
            TextureAtlasSprite particle,
            boolean hasQuads
    ) {
    }
}
