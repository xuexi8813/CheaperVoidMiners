package com.jdz.vmd.mixin.mixins;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.jdz.vmd.api.IVoidMinerOverride;
import com.jdz.vmd.common.tileentities.MTEVoidMinerEXBase;

import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;

/** Plans EX outputs only after GT has successfully finished processing the recipe inputs. */
@Mixin(value = MTEMultiBlockBase.class, remap = false)
public abstract class VMDEXRecipeStartMixin {

    @Inject(method = "checkRecipe()Z", at = @At("RETURN"), require = 1, allow = 1, remap = false)
    private void vmd$planExOutputs(CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && this instanceof IVoidMinerOverride minerOverride
            && (Object) this instanceof MTEVoidMinerEXBase<?>miner
            && miner.getBaseMetaTileEntity()
                .isServerSide()) {
            miner.sealOutputPlan(minerOverride);
        }
    }
}
