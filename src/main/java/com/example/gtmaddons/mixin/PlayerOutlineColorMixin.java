package com.example.gtmaddons.mixin;

import com.example.gtmaddons.PlayerOutlines;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Player outlines: our outline in the chosen colour (players the server makes glow keep the server's colour). */
@Mixin(EntityRenderer.class)
public abstract class PlayerOutlineColorMixin {

	@Inject(method = "extractRenderState", at = @At("RETURN"), require = 0)
	private void gtmaddons$outlineColor(Entity entity, EntityRenderState state, float partialTick, CallbackInfo ci) {
		if (state.outlineColor != EntityRenderState.NO_OUTLINE && !entity.isCurrentlyGlowing() && PlayerOutlines.outlines(entity)) {
			state.outlineColor = PlayerOutlines.color();
		}
	}
}
