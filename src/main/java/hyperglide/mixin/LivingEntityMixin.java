package hyperglide.mixin;

import hyperglide.modules.BounceFly;
import hyperglide.modules.ControlFly;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {
    @Shadow
    private int jumpingCooldown;

    /**
     * Removes the jump delay while Bounce Fly controls movement.
     *
     * @param info injection callback
     */
    @Inject(method = "tickMovement", at = @At("HEAD"))
    private void hyperglide$jump(CallbackInfo info) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || (Object) this != client.player) {
            return;
        }

        Modules modules = Modules.get();
        if (modules == null) return;

        BounceFly module = modules.get(BounceFly.class);
        if (module != null && module.enabled()) {
            this.jumpingCooldown = 0;
        }
    }

    /**
     * Applies flight control before the local player glides.
     *
     * @param info movement callback
     */
    @Inject(method = "travelGliding", at = @At("HEAD"), cancellable = true)
    private void hyperglide$glide(CallbackInfo info) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || (Object) this != client.player) {
            return;
        }

        Modules modules = Modules.get();
        if (modules == null) return;

        ControlFly control = modules.get(ControlFly.class);
        if (control != null && control.pause()) info.cancel();
    }
}
