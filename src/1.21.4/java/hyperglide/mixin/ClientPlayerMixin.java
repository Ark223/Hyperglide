package hyperglide.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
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
     * Prevents gliding from cancelling sprint while bouncing.
     *
     * @param gliding vanilla gliding state
     * @return state used by vanilla sprint cancellation
     */
    @ModifyExpressionValue(method = "shouldStopSprinting", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/network/ClientPlayerEntity;isGliding()Z"
    ))
    private boolean hyperglide$sprint(boolean gliding) {
        if (!gliding) return false;

        Modules modules = Modules.get();
        if (modules == null) return gliding;

        BounceFly module = modules.get(BounceFly.class);
        return module == null || !module.enabled();
    }

    /**
     * Prevents item use from slowing movement while bouncing.
     *
     * @param using vanilla item use state
     * @return state used by vanilla item slowdown
     */
    @ModifyExpressionValue(method = "tickMovement", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/network/ClientPlayerEntity;isUsingItem()Z"
    ))
    private boolean hyperglide$slow(boolean using) {
        if (!using) return false;

        Modules modules = Modules.get();
        if (modules == null) return using;

        BounceFly module = modules.get(BounceFly.class);
        return module == null || !module.enabled();
    }

    /**
     * Prevents item use from cancelling sprint while bouncing.
     *
     * @param using vanilla item use state
     * @return state used by vanilla sprint cancellation
     */
    @ModifyExpressionValue(method = "shouldStopSprinting", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/network/ClientPlayerEntity;isUsingItem()Z"
    ))
    private boolean hyperglide$use(boolean using) {
        if (!using) return false;

        Modules modules = Modules.get();
        if (modules == null) return using;

        BounceFly module = modules.get(BounceFly.class);
        return module == null || !module.enabled();
    }
}
