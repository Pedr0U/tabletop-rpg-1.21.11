package com.pedro.tabletoprpg.client.mixin;

import com.pedro.tabletoprpg.client.AttackLungeAnimator;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Aplica o deslocamento visual do avanco de ataque sem mexer na posicao real. */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {

    @Inject(
            method = "extractEntity(Lnet/minecraft/world/entity/Entity;F)"
                    + "Lnet/minecraft/client/renderer/entity/state/EntityRenderState;",
            at = @At("RETURN")
    )
    private void tabletopRpg$applyAttackLunge(Entity entity, float partialTick,
                                              CallbackInfoReturnable<EntityRenderState> cir) {
        EntityRenderState state = cir.getReturnValue();
        if (state == null) return;
        Vec3 offset = AttackLungeAnimator.getOffset(entity.getId());
        if (offset == Vec3.ZERO) return;
        state.x += offset.x;
        state.y += offset.y;
        state.z += offset.z;
    }
}
