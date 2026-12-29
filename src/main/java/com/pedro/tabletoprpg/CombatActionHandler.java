package com.pedro.tabletoprpg;

import com.pedro.tabletoprpg.item.ModItems;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Fluxo de combate por itens (corpo a corpo / distancia / magia).
 *
 * <p>Servidor autoritativo: valida turno, modo, dono da vez, acao padrao e alcance.
 * O mestre decide ACERTOU/ERROU por botao no chat; o mod nao altera HP.
 */
public final class CombatActionHandler {
    private static final double MELEE_MAX_DISTANCE = 1.6D;

    public enum AttackKind {
        MELEE,
        RANGED,
        MAGIC
    }

    public record PendingAttack(UUID attackerUuid, String attackerName, UUID targetUuid, String targetName,
                                AttackKind kind, String spellName) {
    }

    private static final Map<UUID, PendingAttack> pendingByMaster = new HashMap<>();

    private CombatActionHandler() {
    }

    public static void register() {
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
            if (!(player instanceof ServerPlayer serverPlayer)) {
                return InteractionResult.PASS;
            }
            if (hand != InteractionHand.MAIN_HAND) {
                return InteractionResult.PASS;
            }
            return handleAttackClick(serverPlayer, (ServerLevel) level, hand, entity);
        });

        UseEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
            if (!(player instanceof ServerPlayer serverPlayer)) {
                return InteractionResult.PASS;
            }
            if (hand != InteractionHand.MAIN_HAND) {
                return InteractionResult.PASS;
            }
            // Deixa o CombatController tratar mestre/camera/ficha de ameaca primeiro.
            // Este handler so age para jogador ativo usando item de combate.
            return handleUseClick(serverPlayer, (ServerLevel) level, hand, entity, hitResult != null);
        });
    }

    private static InteractionResult handleAttackClick(ServerPlayer player, ServerLevel level, InteractionHand hand, Entity entity) {
        ItemStack stack = player.getItemInHand(hand);
        AttackKind kind = kindOf(stack);
        if (kind == null) return InteractionResult.PASS;
        return openAttackHud(player, entity, kind);
    }

    private static InteractionResult handleUseClick(ServerPlayer player, ServerLevel level, InteractionHand hand, Entity entity, boolean hasHitResult) {
        ItemStack stack = player.getItemInHand(hand);
        AttackKind kind = kindOf(stack);
        if (kind == null) return InteractionResult.PASS;
        // Nao interfere com o fluxo do mestre/CombatController.
        if (SessionManager.isMaster(player)) return InteractionResult.PASS;
        // O vanilla pode enviar um segundo pacote sem hit result; abrir o HUD
        // uma segunda vez e inofensivo, entao nao descartamos esse pacote.
        return openAttackHud(player, entity, kind);
    }

    private static AttackKind kindOf(ItemStack stack) {
        if (ModItems.isMeleeAttack(stack)) return AttackKind.MELEE;
        if (ModItems.isRangedAttack(stack)) return AttackKind.RANGED;
        if (ModItems.isMagicAttack(stack)) return AttackKind.MAGIC;
        return null;
    }

    public static void requestAttackHud(ServerPlayer player, int kindOrdinal, int targetEntityId) {
        AttackKind kind = attackKind(kindOrdinal);
        MinecraftServer server = player.level().getServer();
        if (kind == null || server == null) return;
        if (kindOf(player.getMainHandItem()) != kind) return;
        Entity target = ((ServerLevel) player.level()).getEntity(targetEntityId);
        if (target == null) target = findEntityById(server, targetEntityId);
        if (target == null || target.level() != player.level()) return;
        UUID hovered = CombatController.getHoveredEntity(player.getUUID());
        if (hovered == null || !hovered.equals(target.getUUID())) return;
        openAttackHud(player, target, kind);
    }

    /** Abre o HUD de ataque; nao consome acao e nao trava o jogador. */
    private static InteractionResult openAttackHud(ServerPlayer player, Entity entity, AttackKind kind) {
        if (CombatActionManager.isAwaitingResolution(player.getUUID())) {
            player.displayClientMessage(Component.translatable("message.tabletoprpg.combat.waiting_master"), true);
            return InteractionResult.FAIL;
        }
        if (!canStartCombatAction(player)) {
            if (SessionManager.getMode() == SessionManager.GameMode.COMBAT
                    && SessionManager.isActivePlayer(player)
                    && !CombatActionManager.canUseStandardAction(player)) {
                player.displayClientMessage(Component.translatable("message.tabletoprpg.combat.no_action"), true);
            }
            return denyIfCombatItem(player);
        }
        Entity target = EntityTargets.resolve(entity);
        if (!isValidTarget(player, target)) return InteractionResult.FAIL;
        if (!isInRange(player, target, kind)) {
            player.displayClientMessage(Component.translatable(kind == AttackKind.MELEE
                    ? "message.tabletoprpg.combat.out_of_range_melee"
                    : "message.tabletoprpg.combat.out_of_range"), true);
            return InteractionResult.FAIL;
        }

        HudOptions options = hudOptions(player, kind);
        if (options.names().isEmpty()) {
            player.sendSystemMessage(Component.translatable(kind == AttackKind.MAGIC
                    ? "message.tabletoprpg.combat.no_spells"
                    : "message.tabletoprpg.combat.no_items"));
            return InteractionResult.FAIL;
        }
        ServerPlayNetworking.send(player, new RpgNetworking.AttackHudOpenPayload(
                kind.ordinal(), target.getId(), target.getName().getString(), options.names(), options.details()));
        return InteractionResult.FAIL;
    }

    private record HudOptions(List<String> names, List<String> details) {}

    private static HudOptions hudOptions(ServerPlayer player, AttackKind kind) {
        SheetData sheet = SessionManager.getSheet(player.getUUID());
        List<String> names = new ArrayList<>();
        List<String> details = new ArrayList<>();
        if (sheet == null) return new HudOptions(names, details);
        if (kind == AttackKind.MAGIC) {
            for (SheetData.Spell spell : sheet.spellbook().spells()) {
                names.add(spell == null || spell.name() == null || spell.name().isBlank()
                        ? Component.translatable("message.tabletoprpg.combat.unnamed_spell").getString()
                        : spell.name().trim());
                details.add(spellDetails(spell));
            }
            return new HudOptions(names, details);
        }
        for (SheetData.InventoryItem item : sheet.inventory().items()) {
            names.add(item == null || item.name() == null || item.name().isBlank()
                    ? "?" : item.name().trim());
            details.add(itemDetails(item));
        }
        return new HudOptions(names, details);
    }

    private static String itemDetails(SheetData.InventoryItem item) {
        if (item == null) return "";
        List<String> lines = new ArrayList<>(4);
        addDetail(lines, "screen.tabletoprpg.attack_hud.detail.type", item.type(), 40);
        addDetail(lines, "screen.tabletoprpg.attack_hud.detail.weight", item.weight() <= 0 ? "" : formatWeight(item.weight()), 24);
        addDetail(lines, "screen.tabletoprpg.attack_hud.detail.description", item.description(), 120);
        return String.join("\n", lines);
    }

    private static String spellDetails(SheetData.Spell spell) {
        if (spell == null) return "";
        List<String> lines = new ArrayList<>(8);
        addDetail(lines, "screen.tabletoprpg.attack_hud.detail.circle", spell.circle() > 0 ? String.valueOf(spell.circle()) : "", 8);
        addDetail(lines, "screen.tabletoprpg.attack_hud.detail.execution", spell.execution(), 40);
        addDetail(lines, "screen.tabletoprpg.attack_hud.detail.range", spell.range(), 40);
        addDetail(lines, "screen.tabletoprpg.attack_hud.detail.target", spell.target(), 40);
        addDetail(lines, "screen.tabletoprpg.attack_hud.detail.duration", spell.duration(), 40);
        addDetail(lines, "screen.tabletoprpg.attack_hud.detail.cost", spell.cost(), 24);
        addDetail(lines, "screen.tabletoprpg.attack_hud.detail.description", spell.description(), 120);
        return String.join("\n", lines);
    }

    private static void addDetail(List<String> lines, String key, String value, int maxChars) {
        String v = value == null ? "" : value.trim();
        if (v.isBlank()) return;
        if (v.length() > maxChars) v = v.substring(0, Math.max(0, maxChars - 3)) + "...";
        lines.add(Component.translatable(key, v).getString());
    }

    private static String formatWeight(float weight) {
        if (weight == (long) weight) return String.valueOf((long) weight);
        return String.format(java.util.Locale.ROOT, "%.2f", weight).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private static boolean isInRange(ServerPlayer player, Entity target, AttackKind kind) {
        double dist = distanceXZ(player.position(), target.position());
        if (kind == AttackKind.MELEE) return dist <= MELEE_MAX_DISTANCE;
        int reach = getAttackReachBlocks(player);
        return reach > 0 && dist <= reach + 0.001D;
    }

    /**
     * Confirmacao do HUD. Consome a acao, trava o jogador e entrega o pedido
     * ao mestre. Cancelar no cliente nao chama este metodo.
     */
    public static int confirmHudAttack(ServerPlayer player, int kindOrdinal, int targetEntityId, int optionIndex) {
        MinecraftServer server = player.level().getServer();
        if (server == null) return 0;
        AttackKind kind = attackKind(kindOrdinal);
        if (kind == null || kindOf(player.getMainHandItem()) != kind) return 0;
        if (CombatActionManager.isAwaitingResolution(player.getUUID())) return 0;
        if (!canStartCombatAction(player)) {
            player.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.not_your_turn"));
            return 0;
        }

        Entity target = ((ServerLevel) player.level()).getEntity(targetEntityId);
        if (target == null) target = findEntityById(server, targetEntityId);
        if (target != null && target.level() != player.level()) return 0;
        target = EntityTargets.resolve(target);
        if (!isValidTarget(player, target)) {
            player.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.invalid_target"));
            return 0;
        }
        if (!isInRange(player, target, kind)) {
            player.sendSystemMessage(Component.translatable(kind == AttackKind.MELEE
                    ? "message.tabletoprpg.combat.out_of_range_melee"
                    : "message.tabletoprpg.combat.out_of_range"));
            return 0;
        }

        HudOptions options = hudOptions(player, kind);
        if (optionIndex < 0 || optionIndex >= options.names().size()) {
            player.sendSystemMessage(Component.translatable(kind == AttackKind.MAGIC
                    ? "message.tabletoprpg.combat.invalid_spell"
                    : "message.tabletoprpg.combat.no_items"));
            return 0;
        }
        String optionName = options.names().get(optionIndex);
        return finishAttack(player, kind, target, optionName);
    }

    /** Consome a acao, anuncia a escolha e entrega a decisao ao mestre. */
    private static int finishAttack(ServerPlayer player, AttackKind kind, Entity target, String optionName) {
        MinecraftServer server = player.level().getServer();
        if (server == null) return 0;
        ServerPlayer master = findMaster(server);
        if (master == null) {
            player.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.no_master"));
            return 0;
        }
        if (!CombatActionManager.consumeStandardAction(player)) {
            player.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.no_action"));
            return 0;
        }

        if (kind == AttackKind.MAGIC) {
            broadcast(server, Component.translatable("message.tabletoprpg.combat.spell_cast",
                    player.getName().getString(), optionName, target.getName().getString()));
        } else {
            broadcast(server, Component.translatable("message.tabletoprpg.combat.used_item",
                    player.getName().getString(), optionName, target.getName().getString()));
        }
        CombatActionManager.markAwaitingResolution(player.getUUID());
        sendCombatLock(player, true);
        createPendingAttack(player, master, target, kind, kind == AttackKind.MAGIC ? optionName : null);
        return 1;
    }

    private static AttackKind attackKind(int ordinal) {
        AttackKind[] values = AttackKind.values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : null;
    }

    private static void sendCombatLock(ServerPlayer player, boolean locked) {
        if (player == null || player.connection == null) return;
        ServerPlayNetworking.send(player, RpgNetworking.PlayerLockPayload.of(locked, SessionManager.getMode()));
    }

    public static int castSpellCommand(ServerPlayer player, int targetEntityId, int spellIndex) {
        MinecraftServer server = player.level().getServer();
        if (server == null) return 0;
        if (CombatActionManager.isAwaitingResolution(player.getUUID())) return 0;
        if (!canStartCombatAction(player)) {
            player.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.not_your_turn"));
            return 0;
        }
        Entity target = ((ServerLevel) player.level()).getEntity(targetEntityId);
        if (target == null) target = findEntityById(server, targetEntityId);
        if (target != null && target.level() != player.level()) return 0;
        target = EntityTargets.resolve(target);
        if (!isValidTarget(player, target)) {
            player.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.invalid_target"));
            return 0;
        }
        if (!isInRange(player, target, AttackKind.MAGIC)) {
            player.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.out_of_range"));
            return 0;
        }
        HudOptions options = hudOptions(player, AttackKind.MAGIC);
        if (spellIndex < 0 || spellIndex >= options.names().size()) {
            player.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.invalid_spell"));
            return 0;
        }
        return finishAttack(player, AttackKind.MAGIC, target, options.names().get(spellIndex));
    }

    /**
     * Turno do mob: o Mestre clica em um jogador adjacente para declarar um
     * ataque corpo a corpo. Abre o mesmo pedido HIT/MISS no chat do Mestre.
     */
    public static InteractionResult handleMasterMobAttack(ServerPlayer master, Entity target) {
        if (!CombatController.isMobTurnActive() || !(target instanceof ServerPlayer player)) {
            return InteractionResult.PASS;
        }
        MinecraftServer server = master.level().getServer();
        if (server == null) return InteractionResult.PASS;
        UUID mobUuid = CombatController.getActiveMobUuid();
        if (mobUuid == null) return InteractionResult.PASS;
        Mob attacker = findMob(server, mobUuid);
        if (attacker == null || !attacker.isAlive()) return InteractionResult.PASS;

        if (pendingByMaster.containsKey(master.getUUID())) {
            master.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.pending_exists"));
            return InteractionResult.FAIL;
        }
        if (distanceXZ(attacker.position(), player.position()) > MELEE_MAX_DISTANCE) {
            master.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.out_of_range_melee"));
            return InteractionResult.FAIL;
        }
        createPendingAttack(attacker, master, player, AttackKind.MELEE, null);
        return InteractionResult.FAIL;
    }

    private static Mob findMob(MinecraftServer server, UUID uuid) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(uuid);
            if (entity instanceof Mob mob) return mob;
        }
        return null;
    }

    private static Entity findEntityByUuid(MinecraftServer server, UUID uuid) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(uuid);
            if (entity != null) return entity;
        }
        return null;
    }

    /** Envia o avanco/retorno visual para todos os jogadores. */
    private static void sendAttackLunge(MinecraftServer server, Entity attacker, Entity target, boolean hit) {
        if (server == null || attacker == null || target == null) return;
        RpgNetworking.AttackLungePayload payload = new RpgNetworking.AttackLungePayload(
                attacker.getId(), target.getId(), hit);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            ServerPlayNetworking.send(p, payload);
        }
    }

    public static int resolvePendingCommand(ServerPlayer master, UUID attackerUuid, boolean hit) {
        if (!SessionManager.isMaster(master)) {
            master.sendSystemMessage(Component.translatable("message.tabletoprpg.master_only_action"));
            return 0;
        }
        PendingAttack pending = pendingByMaster.get(master.getUUID());
        if (pending == null || !pending.attackerUuid().equals(attackerUuid)) {
            master.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.no_pending"));
            return 0;
        }
        pendingByMaster.remove(master.getUUID());
        MinecraftServer server = master.level().getServer();
        if (server == null) return 0;
        ServerPlayer attacker = server.getPlayerList().getPlayer(attackerUuid);
        if (attacker != null) {
            releaseAttackerAfterResolution(attacker, false);
        } else {
            CombatActionManager.clearAwaitingResolution(attackerUuid);
            CombatActionManager.setMovementLockedAfterAction(attackerUuid, false);
        }
        boolean crit = hit && CombatActionManager.consumeCriticalRoll(attackerUuid);
        Entity attackerEntity = attacker != null ? attacker : findEntityByUuid(server, pending.attackerUuid());
        Entity targetEntity = findEntityByUuid(server, pending.targetUuid());
        sendAttackLunge(server, attackerEntity, targetEntity, hit);

        if (hit) {
            broadcast(server, Component.translatable("message.tabletoprpg.combat.hit",
                    pending.attackerName(), pending.targetName()));
            broadcast(server, Component.translatable("message.tabletoprpg.combat.roll_damage", pending.attackerName()));
            if (attacker != null) {
                if (crit) {
                    broadcastCritTitle(server, false);
                } else {
                    sendTitle(attacker, Component.translatable("message.tabletoprpg.combat.title_hit").withStyle(ChatFormatting.RED),
                            Component.translatable("message.tabletoprpg.combat.subtitle_hit").withStyle(ChatFormatting.DARK_RED));
                }
            }
        } else {
            broadcast(server, Component.translatable("message.tabletoprpg.combat.miss",
                    pending.attackerName(), pending.targetName()));
            CombatActionManager.clearCriticalRoll(attackerUuid);
            if (attacker != null) {
                sendTitle(attacker, Component.translatable("message.tabletoprpg.combat.title_miss").withStyle(ChatFormatting.GRAY),
                        Component.translatable("message.tabletoprpg.combat.subtitle_miss").withStyle(ChatFormatting.DARK_GRAY));
            }
        }
        return 1;
    }

    /** Botao CANCEL do Mestre: desfaz o ataque pendente sem efeitos nem som. */
    public static int cancelPendingCommand(ServerPlayer master, UUID attackerUuid) {
        if (!SessionManager.isMaster(master)) {
            master.sendSystemMessage(Component.translatable("message.tabletoprpg.master_only_action"));
            return 0;
        }
        PendingAttack pending = pendingByMaster.get(master.getUUID());
        if (pending == null || !pending.attackerUuid().equals(attackerUuid)) {
            master.sendSystemMessage(Component.translatable("message.tabletoprpg.combat.no_pending"));
            return 0;
        }
        pendingByMaster.remove(master.getUUID());
        MinecraftServer server = master.level().getServer();
        ServerPlayer attacker = server == null ? null : server.getPlayerList().getPlayer(attackerUuid);
        if (attacker != null) {
            releaseAttackerAfterResolution(attacker, false);
        } else {
            CombatActionManager.clearAwaitingResolution(attackerUuid);
            CombatActionManager.setMovementLockedAfterAction(attackerUuid, false);
        }
        CombatActionManager.clearCriticalRoll(attackerUuid);
        if (server != null) {
            broadcast(server, Component.translatable("message.tabletoprpg.combat.cancel",
                    pending.attackerName(), pending.targetName()));
        }
        return 1;
    }

    private static void createPendingAttack(Entity attacker, ServerPlayer master, Entity target, AttackKind kind, String spellName) {
        MinecraftServer server = attacker.level().getServer();
        if (server == null || master == null) return;
        PendingAttack pending = new PendingAttack(attacker.getUUID(), attacker.getName().getString(),
                target.getUUID(), target.getName().getString(), kind, spellName);
        pendingByMaster.put(master.getUUID(), pending);

        Component actionName = switch (kind) {
            case MELEE -> Component.translatable("message.tabletoprpg.combat.kind.melee");
            case RANGED -> Component.translatable("message.tabletoprpg.combat.kind.ranged");
            case MAGIC -> spellName == null || spellName.isBlank()
                    ? Component.translatable("message.tabletoprpg.combat.kind.magic")
                    : Component.translatable("message.tabletoprpg.combat.kind.magic_spell", spellName);
        };
        MutableComponent msg = attacker instanceof ServerPlayer
                ? Component.translatable("message.tabletoprpg.combat.request",
                        attacker.getName().getString(), actionName, target.getName().getString())
                : Component.translatable("message.tabletoprpg.combat.mob_request",
                        attacker.getName().getString(), target.getName().getString());
        master.sendSystemMessage(msg);
        MutableComponent buttons = Component.empty();
        buttons.append(button(Component.translatable("message.tabletoprpg.combat.button.hit"), ChatFormatting.GREEN,
                "/rpg combat resolve " + attacker.getUUID() + " hit",
                Component.translatable("message.tabletoprpg.combat.button.hit_hover")));
        buttons.append(Component.literal("  "));
        buttons.append(button(Component.translatable("message.tabletoprpg.combat.button.miss"), ChatFormatting.RED,
                "/rpg combat resolve " + attacker.getUUID() + " miss",
                Component.translatable("message.tabletoprpg.combat.button.miss_hover")));
        buttons.append(Component.literal("  "));
        buttons.append(button(Component.translatable("message.tabletoprpg.combat.button.cancel"), ChatFormatting.GRAY,
                "/rpg combat resolve " + attacker.getUUID() + " cancel",
                Component.translatable("message.tabletoprpg.combat.button.cancel_hover")));
        master.sendSystemMessage(buttons);

        if (attacker instanceof ServerPlayer player) {
            player.displayClientMessage(Component.translatable("message.tabletoprpg.combat.waiting_master"), true);
        }
    }

    private static MutableComponent button(Component text, ChatFormatting color, String command, Component hover) {
        return Component.literal("[").append(text).append("]").setStyle(Style.EMPTY
                .withColor(color)
                .withBold(true)
                .withClickEvent(new ClickEvent.RunCommand(command))
                .withHoverEvent(new HoverEvent.ShowText(hover)));
    }

    private static void releaseAttackerAfterResolution(ServerPlayer attacker, boolean expired) {
        UUID uuid = attacker.getUUID();
        CombatActionManager.clearAwaitingResolution(uuid);
        if (!expired) {
            BlockPos anchor = CombatController.getPlayerAnchor(uuid);
            boolean stayed = anchor != null && anchor.equals(attacker.blockPosition());
            CombatActionManager.setMovementLockedAfterAction(uuid, !stayed);
            sendCombatLock(attacker, !stayed);
        } else {
            CombatActionManager.setMovementLockedAfterAction(uuid, false);
            sendCombatLock(attacker, false);
        }
    }

    /** Mostra CRIT na tela de todos e toca som de bigorna (pedido do usuario). */
    public static void showCritTitle(ServerPlayer sourcePlayer) {
        MinecraftServer server = sourcePlayer == null ? null : sourcePlayer.level().getServer();
        broadcastCritTitle(server, true);
    }

    private static void broadcastCritTitle(MinecraftServer server, boolean withSound) {
        if (server == null) return;
        java.util.List<ServerPlayer> players = server.getPlayerList().getPlayers();
        for (ServerPlayer p : players) {
            sendTitle(p, Component.translatable("message.tabletoprpg.combat.title_crit").withStyle(ChatFormatting.YELLOW),
                    Component.translatable("message.tabletoprpg.combat.subtitle_crit").withStyle(ChatFormatting.GOLD));
            if (withSound) {
                // Som no proprio jogador: um unico ponto no mundo nao alcanca quem esta longe.
                p.level().playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.ANVIL_LAND,
                        SoundSource.PLAYERS, 1.0F, 1.0F);
            }
        }
    }

    private static void sendTitle(ServerPlayer player, Component title, Component subtitle) {
        player.connection.send(new ClientboundSetTitlesAnimationPacket(5, 40, 10));
        player.connection.send(new ClientboundSetTitleTextPacket(title));
        player.connection.send(new ClientboundSetSubtitleTextPacket(subtitle));
    }

    private static void broadcast(MinecraftServer server, Component message) {
        server.getPlayerList().broadcastSystemMessage(message, false);
    }

    private static ServerPlayer findMaster(MinecraftServer server) {
        if (server == null) return null;
        ServerPlayer first = null;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (SessionManager.isMaster(p)) {
                if (first == null) first = p;
                // prefer online master; any is fine
            }
        }
        return first;
    }

    private static boolean canStartCombatAction(ServerPlayer player) {
        if (SessionManager.getMode() != SessionManager.GameMode.COMBAT) {
            return false;
        }
        if (!SessionManager.isActivePlayer(player)) {
            return false;
        }
        if (!CombatActionManager.canUseStandardAction(player)) {
            return false;
        }
        return SessionManager.canPlayerAct(player);
    }

    private static InteractionResult denyIfCombatItem(ServerPlayer player) {
        // Nao bloqueia outros usos; apenas nao consome. Mensagem so se for jogador ativo sem acao.
        return InteractionResult.PASS;
    }

    private static boolean isValidTarget(ServerPlayer attacker, Entity target) {
        if (target == null || !target.isAlive()) return false;
        if (target.getUUID().equals(attacker.getUUID())) return false;
        // alvos validos: jogadores ou entidades vivas (mobs/creatures)
        return target instanceof ServerPlayer || target instanceof LivingEntity;
    }

    public static int getAttackReachBlocks(ServerPlayer player) {
        SheetData sheet = SessionManager.getSheet(player.getUUID());
        if (sheet == null) return 0;
        float raw = sheet.deslocamento() * SheetModelHolder.current().blocksPerMeter();
        return Math.max(0, Math.min(256, Math.round(raw)));
    }

    private static double distanceXZ(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static Entity findEntityById(MinecraftServer server, int id) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity e = level.getEntity(id);
            if (e != null) return e;
        }
        return null;
    }
}
