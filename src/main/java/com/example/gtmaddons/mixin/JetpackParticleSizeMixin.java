package com.example.gtmaddons.mixin;

import com.example.gtmaddons.JetpackParticles;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Each particle made while a jetpack's exhaust or a gun tracer packet is handled gets its set size, and a tracer its set colour (JetpackParticles, GunTracers). */
@Mixin(ParticleEngine.class)
public abstract class JetpackParticleSizeMixin {

	@Inject(method = "createParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)Lnet/minecraft/client/particle/Particle;", at = @At("RETURN"), require = 0)
	private void gtmaddons$size(ParticleOptions options, double x, double y, double z, double dx, double dy, double dz, CallbackInfoReturnable<Particle> cir) {
		float size = JetpackParticles.sizeNow();
		Particle particle = cir.getReturnValue();
		if (particle == null) return;
		if (size != 1f) particle.scale(size);
		int color = JetpackParticles.colorNow();
		if (color >= 0 && particle instanceof SingleQuadParticle quad) quad.setColor(((color >> 16) & 0xFF) / 255f, ((color >> 8) & 0xFF) / 255f, (color & 0xFF) / 255f);
	}
}
