package hyperglide.mixin;

import hyperglide.modules.ControlFly;
import hyperglide.modules.ElytraTweaks;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.projectile.FireworkRocketEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FireworkRocketEntity.class)
public abstract class FireworkMixin {
    @Shadow
    private LivingEntity shooter;

    /**
     * Forwards firework entities to active flight modules.
     *
     * @param info injection callback
     */
    @Inject(method = "tick", at = @At("HEAD"))
    private void hyperglide$track(CallbackInfo info) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null ||
            this.shooter != client.player) {
            return;
        }

        Modules modules = Modules.get();
        if (modules == null) return;

        FireworkRocketEntity rocket = (FireworkRocketEntity) (Object) this;

        ControlFly control = modules.get(ControlFly.class);
        if (control != null && control.isActive()) {
            control.track(rocket);
        }

        ElytraTweaks tweaks = modules.get(ElytraTweaks.class);
        if (tweaks != null && tweaks.isActive()) {
            tweaks.track(rocket);
        }
    }
}
