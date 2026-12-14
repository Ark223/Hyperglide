package hyperglide.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import hyperglide.modules.BounceFly;
import hyperglide.modules.ControlFly;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayerEntity.class)
public abstract class ClientPlayerMixin {
    @Inject(method = "sendMovementPackets", at = @At("HEAD"))
    private void hyperglide$hold(CallbackInfo info) {
        Modules modules = Modules.get();
        if (modules == null) return;

        ControlFly module = modules.get(ControlFly.class);
        if (module != null) module.hold();
    }

    /**
     * Prevents item use from slowing movement while bouncing.
     *
     * @param speed vanilla item use speed multiplier
     * @return movement speed multiplier used while bouncing
     */
    @ModifyReturnValue(method = "getActiveItemSpeedMultiplier", at = @At("RETURN"))
    private float hyperglide$slow(float speed) {
        Modules modules = Modules.get();
        if (modules == null) return speed;

        BounceFly module = modules.get(BounceFly.class);
        return module != null && module.enabled() ? 1.0F : speed;
    }
}
