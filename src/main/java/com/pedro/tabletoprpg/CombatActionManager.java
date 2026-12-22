package com.pedro.tabletoprpg;

import com.pedro.tabletoprpg.item.ModItems;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Estado da acao padrao de combate do jogador da vez.
 *
 * <p>Cada turno permite UMA acao padrao. A acao e gasta no momento em que
 * o ataque e iniciado ou a magia e escolhida, para um mesmo turno nao gerar varios
 * pedidos ao Mestre. O estado e somente do servidor; o cliente nao decide nada.
 *
 * <p>O "dono" do estado e o UUID do jogador ativo no momento do consumo. Isso evita
 * que uma troca de turno sem o aviso correto deixe o jogador novo com a acao do
 * anterior. A limpeza acontece nos caminhos de troca/fim de turno.
 */
public final class CombatActionManager {
    private static final int HOTBAR_SIZE = 9;

    private static UUID actionOwner;
    private static boolean standardActionUsed;
    /** Jogador que declarou ataque e aguarda HIT/MISS do mestre. */
    private static UUID awaitingResolutionOwner;
    /** Apos resolver: trava movimento se saiu do bloco de inicio do turno. */
    private static final Map<UUID, Boolean> movementLockedAfterAction = new HashMap<>();
    /** Anti-spam com delay: ultimo aviso de movimento bloqueado por jogador. */
    private static final Map<UUID, Long> movementLockWarnedAt = new HashMap<>();
    private static final long MOVEMENT_LOCK_WARN_DELAY_MS = 5000L;
    /** Hotbar original salva antes de colocar os itens de combate. */
    private static final Map<UUID, ItemStack[]> savedHotbars = new HashMap<>();
    /** Ultimo critico natural/critico de rolagem por jogador (consumido no acerto). */
    private static final Map<UUID, Boolean> pendingCrit = new HashMap<>();

    private CombatActionManager() {
    }

    /** Marca que o jogador tirou critico (20 natural / comando de critico). */
    public static void markCriticalRoll(UUID playerUuid) {
        if (playerUuid != null) {
            pendingCrit.put(playerUuid, Boolean.TRUE);
        }
    }

    /** Consome e devolve se havia critico pendente para o jogador. */
    public static boolean consumeCriticalRoll(UUID playerUuid) {
        if (playerUuid == null) {
            return false;
        }
        return Boolean.TRUE.equals(pendingCrit.remove(playerUuid));
    }

    public static void clearCriticalRoll(UUID playerUuid) {
        if (playerUuid != null) {
            pendingCrit.remove(playerUuid);
        }
    }

    /** O jogador da vez ainda pode usar a acao padrao? */
    public static boolean canUseStandardAction(ServerPlayer player) {
        return !standardActionUsed || !player.getUUID().equals(actionOwner);
    }

    /** Consome a acao padrao do jogador, se ele ainda a tem. */
    public static boolean consumeStandardAction(ServerPlayer player) {
        if (!canUseStandardAction(player)) {
            return false;
        }
        actionOwner = player.getUUID();
        standardActionUsed = true;
        return true;
    }

    /** Chamado quando um turno comeca: libera a acao para o novo dono. */
    public static synchronized void beginTurn(UUID activePlayer) {
        if (activePlayer != null && !activePlayer.equals(actionOwner) && actionOwner != null) {
            pendingCrit.remove(actionOwner);
            movementLockedAfterAction.remove(actionOwner);
            movementLockWarnedAt.remove(actionOwner);
            if (actionOwner.equals(awaitingResolutionOwner)) {
                awaitingResolutionOwner = null;
            }
        }
        actionOwner = activePlayer;
        standardActionUsed = false;
        awaitingResolutionOwner = null;
        if (activePlayer != null) {
            movementLockedAfterAction.remove(activePlayer);
            movementLockWarnedAt.remove(activePlayer);
        }
    }

    public static synchronized void markAwaitingResolution(UUID playerUuid) {
        if (playerUuid != null && playerUuid.equals(actionOwner) && standardActionUsed) {
            awaitingResolutionOwner = playerUuid;
        }
    }

    public static synchronized boolean isAwaitingResolution(UUID playerUuid) {
        return playerUuid != null && playerUuid.equals(awaitingResolutionOwner);
    }

    public static synchronized void clearAwaitingResolution(UUID playerUuid) {
        if (playerUuid != null && playerUuid.equals(awaitingResolutionOwner)) {
            awaitingResolutionOwner = null;
        }
    }

    public static synchronized void setMovementLockedAfterAction(UUID playerUuid, boolean locked) {
        if (playerUuid == null) return;
        if (locked) {
            movementLockedAfterAction.put(playerUuid, true);
        } else {
            movementLockedAfterAction.remove(playerUuid);
            movementLockWarnedAt.remove(playerUuid);
        }
    }

    public static synchronized boolean isMovementLockedAfterAction(UUID playerUuid) {
        return playerUuid != null && movementLockedAfterAction.getOrDefault(playerUuid, false);
    }

    /** Retorna true com intervalo minimo para evitar spam. */
    public static synchronized boolean shouldWarnMovementLocked(UUID playerUuid) {
        if (playerUuid == null || !isMovementLockedAfterAction(playerUuid)) return false;
        long now = System.currentTimeMillis();
        Long last = movementLockWarnedAt.get(playerUuid);
        if (last != null && now - last < MOVEMENT_LOCK_WARN_DELAY_MS) return false;
        movementLockWarnedAt.put(playerUuid, now);
        return true;
    }

    /** Chamado quando o turno termina ou a iniciativa e encerrada. */
    public static synchronized void clearTurn() {
        if (actionOwner != null) {
            movementLockedAfterAction.remove(actionOwner);
            movementLockWarnedAt.remove(actionOwner);
            pendingCrit.remove(actionOwner);
        }
        actionOwner = null;
        standardActionUsed = false;
        awaitingResolutionOwner = null;
    }

    /**
     * Coloca os 3 itens de combate na hotbar do jogador.
     *
     * <p>A hotbar original e salva em memoria e restaurada no fim do turno. O
     * inventario principal nao e alterado. Os itens antigos da hotbar nao sao
     * substituidos/perdidos: ficam guardados e voltam ao normal.
     */
    public static void equipCombatHotbar(ServerPlayer player) {
        if (player == null) {
            return;
        }
        // So equipa no modo Combate (pedido do usuario: itens de combate no turno).
        if (SessionManager.getMode() != SessionManager.GameMode.COMBAT) {
            return;
        }
        // Ja equipado? Nao salva de novo, senao perde a hotbar original.
        if (savedHotbars.containsKey(player.getUUID())) {
            return;
        }
        Inventory inv = player.getInventory();
        ItemStack[] saved = new ItemStack[HOTBAR_SIZE];
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            saved[i] = inv.getItem(i).copy();
        }
        savedHotbars.put(player.getUUID(), saved);

        for (int i = 0; i < HOTBAR_SIZE; i++) {
            inv.setItem(i, ItemStack.EMPTY);
        }
        inv.setItem(0, new ItemStack(ModItems.meleeAttack()));
        inv.setItem(1, new ItemStack(ModItems.rangedAttack()));
        inv.setItem(2, new ItemStack(ModItems.magicAttack()));

        inv.setChanged();
        player.inventoryMenu.broadcastChanges();
    }

    /** Restaura a hotbar original do jogador, se estava salva. */
    public static void restoreHotbar(ServerPlayer player) {
        if (player == null) {
            return;
        }
        ItemStack[] saved = savedHotbars.remove(player.getUUID());
        if (saved == null) {
            return;
        }
        Inventory inv = player.getInventory();

        // Remove os itens de combate da hotbar atual (slots 0-2) antes de restaurar.
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            ItemStack current = inv.getItem(i);
            if (isCombatItem(current)) {
                inv.setItem(i, ItemStack.EMPTY);
            }
        }

        // Recoloca a hotbar original no lugar. Se o slot ja tiver algo (item que o
        // jogador pegou durante o turno), preserva e manda o item original para o inventario.
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            ItemStack original = saved[i] == null ? ItemStack.EMPTY : saved[i];
            ItemStack occupying = inv.getItem(i);
            if (!occupying.isEmpty() && !original.isEmpty()) {
                // Slot ocupado por item novo: guarda o original no inventario.
                boolean added = inv.add(original);
                if (!added || !original.isEmpty()) {
                    player.drop(original.copy(), false);
                }
            } else {
                inv.setItem(i, original);
            }
        }
        inv.setChanged();
        player.inventoryMenu.broadcastChanges();
    }

    /** Restaura a hotbar de um jogador pelo UUID (ex.: desconectou/revogou). */
    public static void restoreHotbar(MinecraftServer server, UUID playerUuid) {
        if (server == null || playerUuid == null) {
            return;
        }
        ServerPlayer player = server.getPlayerList().getPlayer(playerUuid);
        if (player != null) {
            restoreHotbar(player);
        } else {
            // Jogador offline: nao da para mexer no inventario agora; descarta o estado.
            savedHotbars.remove(playerUuid);
        }
    }

    /** Remove estado e hotbars salvas (fim de iniciativa/sessao). */
    public static void resetAll(MinecraftServer server) {
        if (server != null) {
            for (UUID uuid : new java.util.ArrayList<>(savedHotbars.keySet())) {
                restoreHotbar(server, uuid);
            }
        }
        savedHotbars.clear();
        clearTurn();
    }

    private static boolean isCombatItem(ItemStack stack) {
        return ModItems.isMeleeAttack(stack) || ModItems.isRangedAttack(stack) || ModItems.isMagicAttack(stack);
    }
}
