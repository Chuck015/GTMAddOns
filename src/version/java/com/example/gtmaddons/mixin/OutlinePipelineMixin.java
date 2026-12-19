package com.example.gtmaddons.mixin;

import com.example.gtmaddons.PlayerOutlines;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import net.minecraft.client.renderer.RenderPipelines;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;

/**
 * Player outlines (1.21.11): the two entity outline pipelines (outline_cull, outline_no_cull) get a depth test (LEQUAL; vanilla has
 * none, which is why Glowing shows through walls). The outline image's depth is cleared to the far end each frame, so this changes
 * nothing until PlayerOutlines.copyDepth puts the world's depth in it. Counts itself in PlayerOutlines.pipelinesRebuilt (the fail-safe).
 */
@Mixin(RenderPipelines.class)
public abstract class OutlinePipelineMixin {

	@Redirect(method = "<clinit>", require = 0,
			at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/pipeline/RenderPipeline$Builder;build()Lcom/mojang/blaze3d/pipeline/RenderPipeline;"),
			slice = @Slice(from = @At(value = "CONSTANT", args = "stringValue=pipeline/outline_cull"),
					to = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/RenderPipelines;OUTLINE_NO_CULL:Lcom/mojang/blaze3d/pipeline/RenderPipeline;", opcode = Opcodes.PUTSTATIC)))
	private static RenderPipeline gtmaddons$depthTested(RenderPipeline.Builder builder) {
		PlayerOutlines.pipelinesRebuilt++;
		return builder.withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST).build();
	}
}
