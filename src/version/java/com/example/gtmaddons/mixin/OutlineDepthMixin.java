package com.example.gtmaddons.mixin;

import com.example.gtmaddons.PlayerOutlines;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Player outlines (1.21.11): right before entities are drawn (after the outline image is cleared), the world's depth into it. */
@Mixin(LevelRenderer.class)
public abstract class OutlineDepthMixin {

	@Inject(method = "submitEntities", at = @At("HEAD"), require = 0)
	private void gtmaddons$outlineDepth(PoseStack poseStack, LevelRenderState state, SubmitNodeCollector collector, CallbackInfo ci) {
		PlayerOutlines.copyDepth();
	}
}
