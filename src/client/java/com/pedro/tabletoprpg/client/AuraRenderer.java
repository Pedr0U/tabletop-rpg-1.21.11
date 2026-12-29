package com.pedro.tabletoprpg.client;

import com.pedro.tabletoprpg.RpgNetworking;
import com.pedro.tabletoprpg.item.ModItems;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;

/**
 * Indicadores de movimento/ataque no chao como blocos translucidos.
 * Azul=movimento, verde=bloco inicial (nunca substituido), vermelho/amarelo/roxo=ataque.
 *
 * <p>Usa o sistema de gizmos do vanilla ({@link Gizmos#cuboid}), o mesmo usado pelo
 * DebugRenderer, registrado em AFTER_ENTITIES. Isso evita gerenciar RenderTypes ou
 * BufferBuilders manualmente (que em 1.21.11 causava "Not building!").
 */
public final class AuraRenderer {

    private static final int MOVE_FILL = ARGB.colorFromFloat(0.055F, 0.20F, 0.55F, 1.0F);
    private static final int START_FILL = ARGB.colorFromFloat(0.11F, 0.20F, 1.0F, 0.25F);
    private static final int MELEE_FILL = ARGB.colorFromFloat(0.07F, 1.0F, 0.20F, 0.20F);
    private static final int RANGED_FILL = ARGB.colorFromFloat(0.07F, 1.0F, 0.90F, 0.20F);
    private static final int MAGIC_FILL = ARGB.colorFromFloat(0.075F, 0.75F, 0.25F, 1.0F);
    private static final int BORDER_ALPHA = 35;
    private static final int ATTACK_BORDER_ALPHA = 55;
    private static final double MELEE_RADIUS = 1.6D;
    private static final float TOP_OFFSET = 0.06F;
    private static final float SLAB_HEIGHT = 0.02F;
    private static final float ATTACK_LAYER_OFFSET = 0.03F;
    private static final int PERSIST_MILLIS = 200;

    private static int lastLoggedCount = -1;

    private AuraRenderer() {
    }

    public static void register() {
        WorldRenderEvents.AFTER_ENTITIES.register(context -> {
            ClientLevel level = Minecraft.getInstance().level;
            if (level == null) return;
            try {
                render(level);
            } catch (Throwable t) {
                TabletopRpgClient.LOGGER.error("[TabletopRPG] AuraRenderer: falha ao desenhar auras", t);
            }
        });
    }

    private record AttackOverlay(double cx, double cz, double radius, int color) {
        boolean contains(int bx, int bz) {
            double dx = (bx + 0.5D) - cx;
            double dz = (bz + 0.5D) - cz;
            return (dx * dx + dz * dz) <= radius * radius;
        }
    }

    private static void render(ClientLevel level) {
        AttackOverlay attack = TabletopRpgClient.isCombatMode() ? attackOverlay() : null;
        List<RpgNetworking.AuraStatePayload.AuraData> auras = TabletopRpgClient.auras;
        boolean hasMovementAuras = !TabletopRpgClient.isFreeMode() && auras != null && !auras.isEmpty();
        if (!hasMovementAuras) {
            lastLoggedCount = -1;
            if (attack == null) return;
        }
        if (hasMovementAuras && auras.size() != lastLoggedCount) {
            lastLoggedCount = auras.size();
            TabletopRpgClient.LOGGER.info("[TabletopRPG] AuraRenderer: renderizando {} aura(s)", auras.size());
        }

        // Camada 1: movimento (azul) + bloco inicial (verde), sempre visiveis.
        if (hasMovementAuras) {
            for (RpgNetworking.AuraStatePayload.AuraData aura : auras) {
                drawMovementAura(level, aura);
            }
        }
        // Camada 2: ataque (vermelho/amarelo/roxo) SOBREPOSTA ao movimento,
        // para os dois limites aparecerem ao mesmo tempo ao segurar um item de ataque.
        if (attack != null) {
            drawAttackOverlay(level, attack, hasMovementAuras ? auras : null);
        }
    }

    private static AttackOverlay attackOverlay() {
        Player player = Minecraft.getInstance().player;
        if (player == null) return null;
        ItemStack stack = player.getMainHandItem();
        boolean melee = ModItems.isMeleeAttack(stack);
        boolean ranged = ModItems.isRangedAttack(stack);
        boolean magic = ModItems.isMagicAttack(stack);
        if (!melee && !ranged && !magic) return null;
        if (melee) return new AttackOverlay(player.getX(), player.getZ(), MELEE_RADIUS, MELEE_FILL);
        double radius = TabletopRpgClient.hoverMaxDistance;
        if (radius <= 0) radius = 9.0D;
        return new AttackOverlay(player.getX(), player.getZ(), radius, magic ? MAGIC_FILL : RANGED_FILL);
    }

    private static void drawMovementAura(ClientLevel level, RpgNetworking.AuraStatePayload.AuraData aura) {
        int centerX = Mth.floor(aura.x());
        int centerZ = Mth.floor(aura.z());
        int radius = Math.max(0, aura.radius());
        double rSq = (double) radius * (double) radius;

        for (int bx = centerX - radius; bx <= centerX + radius; bx++) {
            for (int bz = centerZ - radius; bz <= centerZ + radius; bz++) {
                double dx = (bx + 0.5D) - aura.x();
                double dz = (bz + 0.5D) - aura.z();
                if ((dx * dx + dz * dz) > rSq) continue;
                boolean isStart = (bx == centerX && bz == centerZ);
                drawBlock(level, bx, bz, isStart ? START_FILL : MOVE_FILL, 0.0F, BORDER_ALPHA);
            }
        }
    }

    private static void drawAttackOverlay(ClientLevel level, AttackOverlay attack,
                                          List<RpgNetworking.AuraStatePayload.AuraData> auras) {
        int centerX = Mth.floor(attack.cx());
        int centerZ = Mth.floor(attack.cz());
        int radius = (int) Math.ceil(attack.radius());
        for (int bx = centerX - radius; bx <= centerX + radius; bx++) {
            for (int bz = centerZ - radius; bz <= centerZ + radius; bz++) {
                if (!attack.contains(bx, bz)) continue;
                if (isAnyMovementStart(bx, bz, auras)) continue;
                drawBlock(level, bx, bz, attack.color(), ATTACK_LAYER_OFFSET, ATTACK_BORDER_ALPHA);
            }
        }
    }

    private static boolean isAnyMovementStart(int bx, int bz,
                                              List<RpgNetworking.AuraStatePayload.AuraData> auras) {
        if (auras == null || auras.isEmpty() || TabletopRpgClient.isFreeMode()) return false;
        for (RpgNetworking.AuraStatePayload.AuraData aura : auras) {
            if (Mth.floor(aura.x()) == bx && Mth.floor(aura.z()) == bz) return true;
        }
        return false;
    }

    /** Bloco translucido no topo do terreno, com borda sutil. */
    private static void drawBlock(ClientLevel level, int bx, int bz, int fillColor,
                                  float yOffset, int borderAlpha) {
        double y = topY(level, bx, bz) + yOffset;
        float x0 = (float) bx + 0.02F;
        float x1 = (float) (bx + 1) - 0.02F;
        float z0 = (float) bz + 0.02F;
        float z1 = (float) (bz + 1) - 0.02F;
        int border = (fillColor & 0x00FFFFFF) | (borderAlpha << 24);
        GizmoStyle style = GizmoStyle.strokeAndFill(border, 1.0F, fillColor);
        Gizmos.cuboid(new AABB(x0, y, z0, x1, y + SLAB_HEIGHT, z1), style).persistForMillis(PERSIST_MILLIS);
    }

    private static double topY(ClientLevel level, int bx, int bz) {
        // getHeight devolve a superficie (Y do bloco mais alto + 1).
        int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
        int baseY = Mth.floor(level.getMinY());
        surfaceY = Math.max(baseY, surfaceY);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(bx, surfaceY - 1, bz);
        BlockState state = level.getBlockState(pos);

        if (!state.getFluidState().isEmpty()) {
            double waterTop = (surfaceY - 1) + state.getFluidState().getHeight(level, pos);
            return Math.max(waterTop, surfaceY) + TOP_OFFSET;
        }

        VoxelShape shape = shapeFor(level, pos, state);
        if (shape == null || shape.isEmpty()) return surfaceY + TOP_OFFSET;
        var b = shape.bounds();
        boolean fullCube = b.minX <= 0.01 && b.minY <= 0.01 && b.minZ <= 0.01
                && b.maxX >= 0.99 && b.maxY >= 0.99 && b.maxZ >= 0.99;
        if (fullCube) return surfaceY + TOP_OFFSET;
        boolean coversFullXZ = b.minX <= 0.01 && b.minZ <= 0.01 && b.maxX >= 0.99 && b.maxZ >= 0.99;
        boolean floorLikeTop = coversFullXZ && b.minY <= 0.01 && b.maxY > 0.0D;
        if (floorLikeTop) return (surfaceY - 1) + b.maxY + TOP_OFFSET;
        return groundBelow(level, bx, bz, surfaceY - 2);
    }

    private static double groundBelow(ClientLevel level, int bx, int bz, int belowY) {
        BlockPos.MutableBlockPos belowPos = new BlockPos.MutableBlockPos(bx, belowY, bz);
        BlockState below = level.getBlockState(belowPos);
        if (!below.getFluidState().isEmpty()) {
            double waterTop = belowY + below.getFluidState().getHeight(level, belowPos);
            return Math.max(waterTop, belowY + 1.0D) + TOP_OFFSET;
        }
        VoxelShape shape = shapeFor(level, belowPos, below);
        if (shape != null && !shape.isEmpty()) {
            var b = shape.bounds();
            boolean fullCube = b.minX <= 0.01 && b.minY <= 0.01 && b.minZ <= 0.01
                    && b.maxX >= 0.99 && b.maxY >= 0.99 && b.maxZ >= 0.99;
            if (fullCube) return belowY + 1.0D + TOP_OFFSET;
            boolean coversFullXZ = b.minX <= 0.01 && b.minZ <= 0.01 && b.maxX >= 0.99 && b.maxZ >= 0.99;
            boolean floorLikeTop = coversFullXZ && b.minY <= 0.01 && b.maxY > 0.0D;
            if (floorLikeTop) return belowY + b.maxY + TOP_OFFSET;
        }
        return belowY + 1.0D + TOP_OFFSET;
    }

    private static VoxelShape shapeFor(ClientLevel level, BlockPos pos, BlockState state) {
        if (state == null || state.isAir()) return null;
        try {
            VoxelShape shape = state.getCollisionShape(level, pos);
            if (shape.isEmpty()) shape = state.getShape(level, pos);
            return shape;
        } catch (Throwable t) {
            return null;
        }
    }
}
