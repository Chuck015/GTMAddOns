package com.example.gtmaddons.mixin;

import com.example.gtmaddons.InputChecks;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Every attack the game sends on an entity, the moment before it goes out (InputChecks). */
@Mixin(MultiPlayerGameMode.class)
public abstract class AttackMixin {

	@Inject(method = "attack", at = @At("HEAD"), require = 0)
	private void gtmaddons$onAttack(Player player, Entity target, CallbackInfo ci) {
		InputChecks.INSTANCE.onAttack(target);
	}
}
