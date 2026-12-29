package com.pedro.tabletoprpg.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;

/**
 * "Avanco e retorno" visual de um ataque resolvido pelo Mestre (HIT ou MISS).
 *
 * <p>O atacante se desloca ate junto do alvo e volta a posicao em que estava
 * quando o ataque foi declarado, como em RPGs de turno. O deslocamento e
 * aplicado APENAS como offset de render ({@code EntityRenderState.x/y/z}),
 * sem alterar a posicao fisica nem o HP de ninguem. Por isso funciona com
 * qualquer mob (inclusive os adicionados por outros mods) e com o proprio
 * jogador local.
 *
 * <p>No instante do contato:
 * <ul>
 *   <li>HIT: o alvo pisca em vermelho ({@link LivingEntity#animateHurt}) --
 *       no player isso tambem ativa as bordas vermelhas e o tilt vanilla,
 *       porque o GameRenderer le hurtTime/hurtDuration da camera -- e toca
 *       {@code minecraft:entity.player.hurt}.</li>
 *   <li>MISS: apenas toca {@code minecraft:entity.breeze.deflect}.</li>
 * </ul>
 */
public final class AttackLungeAnimator {

    private static final long FORWARD_MS = 220L;
    private static final long TOTAL_MS = 650L;
    private static final double STOP_GAP = 0.85D;
    private static final double MAX_TRAVEL = 1.6D;

    private static final Map<Integer, Lunge> ACTIVE = new HashMap<>();

    private AttackLungeAnimator() {
    }

    private static final class Lunge {
        final int attackerId;
        final int targetId;
        final boolean hit;
        final Vec3 start;
        final Vec3 peak;
        final long startedAtNanos;
        boolean effectsApplied;

        Lunge(int attackerId, int targetId, boolean hit, Vec3 start, Vec3 peak) {
            this.attackerId = attackerId;
            this.targetId = targetId;
            this.hit = hit;
            this.start = start;
            this.peak = peak;
            this.startedAtNanos = System.nanoTime();
        }
    }

    public static void start(int attackerEntityId, int targetEntityId, boolean hit) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        Entity attacker = level.getEntity(attackerEntityId);
        Entity target = level.getEntity(targetEntityId);
        if (attacker == null) {
            applyEffects(level, targetEntityId, null, hit);
            return;
        }
        Vec3 origin = attacker.position();
        Vec3 destination = target != null ? target.position() : origin;
        double dx = destination.x - origin.x;
        double dz = destination.z - origin.z;
        double dist = Math.hypot(dx, dz);
        Vec3 peak;
        if (dist > 1.0E-4D) {
            double travel = Math.min(MAX_TRAVEL, Math.max(0.0D, dist - STOP_GAP));
            peak = origin.add(dx * (travel / dist), 0.0D, dz * (travel / dist));
        } else {
            peak = origin;
        }
        ACTIVE.put(attackerEntityId, new Lunge(attackerEntityId, targetEntityId, hit, origin, peak));
    }

    /** Offset visual a somar na posicao de render da entidade (ou ZERO). */
    public static Vec3 getOffset(int entityId) {
        Lunge lunge = ACTIVE.get(entityId);
        if (lunge == null) return Vec3.ZERO;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            ACTIVE.remove(entityId);
            return Vec3.ZERO;
        }
        long elapsedMs = (System.nanoTime() - lunge.startedAtNanos) / 1_000_000L;
        if (elapsedMs >= TOTAL_MS) {
            ACTIVE.remove(entityId);
            if (!lunge.effectsApplied) {
                lunge.effectsApplied = true;
                applyEffects(level, lunge.targetId, lunge.peak, lunge.hit);
            }
            return Vec3.ZERO;
        }
        double factor;
        if (elapsedMs < FORWARD_MS) {
            double t = (double) elapsedMs / (double) FORWARD_MS;
            factor = 1.0D - Math.pow(1.0D - t, 3.0D); // ease-out na ida
        } else {
            if (!lunge.effectsApplied) {
                lunge.effectsApplied = true;
                applyEffects(level, lunge.targetId, lunge.peak, lunge.hit);
            }
            double t = (double) (elapsedMs - FORWARD_MS) / (double) (TOTAL_MS - FORWARD_MS);
            factor = 1.0D - (t * t * (3.0D - 2.0D * t)); // smoothstep na volta
        }
        return lunge.peak.subtract(lunge.start).scale(factor);
    }

    private static void applyEffects(ClientLevel level, int targetEntityId, Vec3 fallbackPos, boolean hit) {
        Entity target = level.getEntity(targetEntityId);
        if (hit && target instanceof LivingEntity living) {
            living.animateHurt(0.0F);
        }
        Vec3 pos = target != null ? target.position() : fallbackPos;
        if (pos == null) return;
        // ClientLevel.playSound exige source == Minecraft.player; playLocalSound
        // toca o som posicional no cliente de fato (equivalente ao /playsound).
        level.playLocalSound(pos.x, pos.y, pos.z,
                hit ? SoundEvents.PLAYER_HURT : SoundEvents.BREEZE_DEFLECT,
                SoundSource.PLAYERS, 1.0F, 1.0F, false);
    }
}
