package me.haiztek.xray.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import me.haiztek.xray.config.XrayConfig;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin
{
    @Unique
    private boolean xray$targetsOnly;

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void xray$captureRenderMode(
            PoseStack poseStack,
            float partialTick,
            long finishTimeNano,
            boolean renderBlockOutline,
            Camera camera,
            GameRenderer gameRenderer,
            LightTexture lightTexture,
            Matrix4f projectionMatrix,
            CallbackInfo callback)
    {
        xray$targetsOnly = Boolean.TRUE.equals(XrayConfig.ENABLED.get());
    }

    @Inject(method = "renderChunkLayer", at = @At("HEAD"), cancellable = true)
    private void xray$hideChunkLayer(
            RenderType renderType,
            PoseStack poseStack,
            double cameraX,
            double cameraY,
            double cameraZ,
            Matrix4f projectionMatrix,
            CallbackInfo callback)
    {
        if (xray$targetsOnly)
        {
            callback.cancel();
        }
    }

    @Inject(method = "renderHitOutline", at = @At("HEAD"), cancellable = true)
    private void xray$hideBlockOutline(
            PoseStack poseStack,
            VertexConsumer consumer,
            Entity entity,
            double cameraX,
            double cameraY,
            double cameraZ,
            BlockPos pos,
            BlockState state,
            CallbackInfo callback)
    {
        if (xray$targetsOnly)
        {
            callback.cancel();
        }
    }

    @Redirect(
            method = "renderLevel",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher;render(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V"))
    private void xray$renderBlockEntity(
            BlockEntityRenderDispatcher dispatcher,
            BlockEntity blockEntity,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource buffers)
    {
        if (!xray$targetsOnly)
        {
            dispatcher.render(blockEntity, partialTick, poseStack, buffers);
        }
    }
}
