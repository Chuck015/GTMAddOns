package com.example.gtmaddons.mixin;

import com.example.gtmaddons.PlayerOutlines;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Player outlines: the players PlayerOutlines picks get the game's outline (depth tested, see PlayerOutlines). */
@Mixin(Minecraft.class)
public abstract class PlayerOutlineMixin {

	@Inject(method = "shouldEntityAppearGlowing", at = @At("RETURN"), cancellable = true, require = 0)
	private void gtmaddons$outline(Entity entity, CallbackInfoReturnable<Boolean> cir) {
		if (!cir.getReturnValueZ() && PlayerOutlines.outlines(entity)) cir.setReturnValue(true);
	}
}
