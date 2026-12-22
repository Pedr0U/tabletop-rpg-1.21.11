package com.pedro.tabletoprpg.client.mixin;

import com.pedro.tabletoprpg.RpgNetworking;
import com.pedro.tabletoprpg.client.SpectatorCameraController;
import com.pedro.tabletoprpg.client.TabletopRpgClient;
import net.minecraft.client.Minecraft;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Controles de espectador enquanto o jogador está "travado" (FASE 2):
 * <ul>
 *   <li><b>Carrossel de alvos</b>: clique esquerdo = próximo alvo, clique
 *       direito = alvo anterior. Os cliques são "engolidos" no início de
 *       {@code handleKeybinds()}, antes do processamento padrão do jogo, então
 *       o jogador travado não ataca nem usa itens (o servidor já bloqueia, mas
 *       isso evita a animação de braço no cliente).</li>
 *   <li><b>F5 bloqueado</b>: a perspectiva é controlada pelos modos de câmera
 *       (tecla V), não pela troca vanilla de perspectiva.</li>
 * </ul>
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    @Shadow
    public Options options;

    @Inject(method = "handleKeybinds", at = @At("HEAD"))
    private void tabletopRpg$spectatorControls(CallbackInfo ci) {
        if (TabletopRpgClient.locked) {
            while (this.options.keyAttack.consumeClick()) {
                SpectatorCameraController.cycleNext();
            }
            while (this.options.keyUse.consumeClick()) {
                SpectatorCameraController.cyclePrev();
            }
            while (this.options.keyTogglePerspective.consumeClick()) {
                // Intencionalmente vazio: engole o clique.
            }
            return;
        }

        // Ataque: enquanto segura um item de combate no turno, o clique e
        // convertido em pedido de HUD para o servidor. Funciona mesmo quando
        // o alvo esta alem do alcance vanilla de interacao (3 blocos), usando
        // o mesmo hover que acende o brilho local.
        if (TabletopRpgClient.isCombatMode() && net.minecraft.client.Minecraft.getInstance().player != null) {
            TabletopRpgClient.AttackRangeMode mode =
                    TabletopRpgClient.getHeldAttackMode(net.minecraft.client.Minecraft.getInstance().player);
            int kind = switch (mode) {
                case MELEE -> 0;
                case RANGED -> 1;
                case MAGIC -> 2;
                case NONE -> -1;
            };
            if (kind >= 0) {
                boolean attack = this.options.keyAttack.consumeClick();
                boolean use = this.options.keyUse.consumeClick();
                int targetId = TabletopRpgClient.findHoveredAttackEntityId(net.minecraft.client.Minecraft.getInstance());
                if ((attack || use) && targetId >= 0) {
                    // Hover primeiro: o servidor so aceita o pedido se o alvo
                    // corresponder ao que este cliente esta mirando agora.
                    ClientPlayNetworking.send(new RpgNetworking.HoverPayload(targetId));
                    ClientPlayNetworking.send(new RpgNetworking.AttackHudRequestPayload(kind, targetId));
                }
            }
        }
    }
}