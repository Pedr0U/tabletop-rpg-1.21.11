package com.pedro.tabletoprpg.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.pedro.tabletoprpg.InitiativeSync;
import com.pedro.tabletoprpg.RpgNetworking;
import com.pedro.tabletoprpg.SheetModel;
import com.pedro.tabletoprpg.SheetModelHolder;
import com.pedro.tabletoprpg.item.ModItems;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class TabletopRpgClient implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("tabletop-rpg-client");
    public static KeyMapping rpgMenuKey;

    /**
     * Tecla V: cicla o modo de câmera de espectador (3ª Pessoa -> 1ª Pessoa ->
     * TopDown -> Livre). Funciona travado ou não (o modo persiste como
     * preferência). Usado pelo {@link SpectatorCameraController}.
     */
    public static KeyMapping rpgCameraModeKey;

    /**
     * Tecla do Mestre: liga/desliga o <b>modo de câmera de espectador</b>.
     *
     * <p>O jogador comum nao precisa dela: a câmera de espectador dele liga
     * sozinha quando ele fica travado (o turno e de outra pessoa). O Mestre
     * nunca e travado pelo servidor, entao precisa de um jeito proprio de
     * entrar no mesmo modo -- e e esta tecla.
     *
     * <p>Uma vez dentro, o comportamento e <b>igual ao do jogador travado</b>:
     * a tecla V cicla os quatro modos de câmera e o clique direito troca de
     * alvo (ver {@link SpectatorCameraController}).
     */
    public static KeyMapping rpgSpectatorKey;

    /** Categoria do mod na tela de Controles (aba propria, fora de "Miscellaneous"). */
    private static KeyMapping.Category rpgCategory = null;

    /**
     * UUID do jogador ativo (turno atual) como string; vazio ("") quando não
     * há turno ativo. Atualizado via {@link RpgNetworking.ActivePlayerPayload}.
     * Usado pelo espectador para saber se o alvo espectado está no turno dele
     * (câmera 3ª pessoa = mouse do espectador em vez da órbita automática).
     */
    public static volatile String activePlayerUuid = "";

    /**
     * True quando o jogador está "travado" (modo investigação/combate e não é o
     * turno dele). Usado pelo mixin LocalPlayerMixin para impedir o movimento
     * local, evitando o efeito de "rubber-banding". Atualizado via payload
     * {@link RpgNetworking.PlayerLockPayload}.
     */
    public static volatile boolean locked = false;

    /** Quando travado, os controles de espectador (carrossel/camera) estao liberados? */
    public static volatile boolean spectatorControls = true;

    /**
     * Modo de jogo da sessao, como <b>ordinal</b> de
     * {@link com.pedro.tabletoprpg.SessionManager.GameMode}.
     *
     * <p><b>Para que o cliente precisa saber (26/09/2026):</b> o servidor
     * reenvia {@code locked} para todo mundo a cada mudanca de modo e a cada
     * troca de turno. O cliente nao consegue distinguir "meu turno comecou" de
     * "o mestre trocou o modo da sessao" so olhando {@link #locked}: nos dois
     * casos o valor vira {@code false}. {@link SpectatorCameraController} usa a
     * mudanca deste ordinal para nao trocar a camera do jogador a toa.
     *
     * <p>Guarda o ordinal, e nao o enum, para nao acoplar o cliente a uma
     * classe do servidor. {@link #isFreeMode()} valida o indice.
     */
    public static volatile int gameModeOrdinal = 0;

    /**
     * true quando a sessao esta no modo Livre.
     *
     * <p>Desde 26/09/2026 a camera livre vale em TODOS os modos, entao isto ja
     * nao decide nada de camera. O que ainda depende do modo e o
     * {@link SessionManager.GameMode} do servidor.
     */
    public static boolean isFreeMode() {
        return gameModeOrdinal == 0; // SessionManager.GameMode.FREE
    }

    /**
     * true quando a sessao esta no modo <b>Combate</b>.
     *
     * <p>Ordinal 2 de {@link com.pedro.tabletoprpg.SessionManager.GameMode}.
     * O hover de entidade (o contorno de mira) so existe neste modo.
     */
    public static boolean isCombatMode() {
        return gameModeOrdinal == 2; // SessionManager.GameMode.COMBAT
    }

    /**
     * true quando o jogador local e o <b>Mestre</b> da sessao.
     *
     * <p>O servidor e a unica parte que sabe quem e o Mestre, entao a flag
     * chega por payload e nunca e deduzida aqui: o retrato das trancas
     * ({@link RpgNetworking.BlockLocksPayload}, enviado no JOIN) e o menu da
     * sessao ({@link RpgNetworking.MenuDataPayload}, enviado quando o Mestre
     * aperta R). Os dois carregam o {@code isMaster} do proprio jogador.
     *
     * <p>Usado para liberar a tecla de câmera de espectador (so o Mestre entra
     * no carrossel de alvos) e o item da Camera Tool.
     */
    public static volatile boolean isMaster = false;

    static boolean pendingMasterSessionList = false;

    /**
     * True quando o personagem está <b>deitado</b> (HP da ficha &lt;= 0).
     *
     * <p><b>FACT (regra do usuário):</b> HP &lt;= 0 deixa o personagem deitado
     * e ele NÃO morre. Como o HP da ficha é a fonte da verdade do personagem e
     * a vida real do Minecraft é uma camada separada (o jogador já é imune a
     * dano físico — ver {@code DamageControlHandler}), este estado é
     * exatamente o inverso de "morto": é "incapaz de andar".
     *
     * <p>Atualizado via {@link RpgNetworking.DownedStatePayload}. O mixin
     * {@code LocalPlayerMixin} usa esta flag para congelar o movimento local
     * (e, de brinde, a pose local, que de outro modo o cliente recomputaria
     * para STANDING).
     */
    public static volatile boolean downed = false;

    /** Edge detection do clique direito para abertura remota de container. */
    private static boolean wasUseDown = false;

    /**
     * UUIDs de TODOS os personagens que o servidor marcou como deitados.
     *
     * <p><b>FACT (por que um conjunto e nao so a flag acima):</b> o cliente
     * recalcula a pose de todos os jogadores a cada tick
     * ({@code Player.tick()} -&gt; {@code updatePlayerPose()}), inclusive dos
     * outros jogadores que estou vendo. Se so o proprio jogador soubesse que
     * esta deitado, o cliente levantaria os caidos que aparecem na tela — e o
     * mestre, que e justamente quem precisa ver quem esta no chao, teria uma
     * visao errada. Por isso o servidor transmite o estado a todos
     * (ver {@link RpgNetworking.DownedStatePayload}).     *
     * <p>Concorrente: o receptor roda numa tarefa do cliente e o mixin de pose
     * roda no tick do render, em outra thread.
     */
    public static final Set<UUID> downedPlayers = ConcurrentHashMap.newKeySet();

    /**
     * Este personagem (o jogador local) esta deitado?
     *
     * <p>Truque importante: a verificacao e feita pelo UUID do jogador local e
     * nao pela flag {@link #downed}, porque quando a tela e aberta pela
     * primeira vez o payload pode ainda nao ter chegado.
     */
    public static boolean isDowned(Player player) {
        return player != null && downedPlayers.contains(player.getUUID());
    }

    /**
     * Estado atual do ciclo dia/noite (gamerule advance_time) conhecido pelo
     * cliente. Atualizado via {@link RpgNetworking.DayNightCycleStatePayload}
     * quando o mestre abre as Settings. Usado para o botão da tela de
     * configurações refletir o estado real do servidor.
     */
    public static volatile boolean dayNightCycleEnabled = true;

    /**
     * Se os jogadores (não-mestre) podem quebrar blocos. Atualizado via
     * {@link RpgNetworking.BlockBreakSettingStatePayload} quando o mestre abre
     * as Settings ou muda a permissão. Usado para o botão da tela de
     * configurações refletir o estado real do servidor.
     */
    public static volatile boolean playersCanBreakBlocks = false;

    /**
     * Se os jogadores (não-mestre) podem colocar blocos. Atualizado via
     * {@link RpgNetworking.PlaceBlockSettingStatePayload} quando o mestre abre
     * as Settings ou muda a permissão. Usado para o botão da tela de
     * configurações refletir o estado real do servidor.
     */
    public static volatile boolean playersCanPlaceBlocks = false;

    /**
     * Limite de mestres da sessão (1..5) conhecido pelo cliente. Atualizado via
     * {@link RpgNetworking.MaxMastersSettingStatePayload} quando o mestre abre
     * as Settings ou muda o limite. Usado para o botão da tela de
     * configurações refletir o estado real do servidor.
     */
    public static volatile int maxMasters = 1;

    /**
     * Se os mobs podem spawnar sozinhos no mundo. Atualizado via
     * {@link RpgNetworking.MobSpawnSettingStatePayload} quando o mestre abre
     * as Settings ou muda a opção. Usado para o botão da tela de configurações
     * refletir o estado real do servidor.
     */
    public static volatile boolean mobsCanSpawn = true;

    /**
     * Se os mobs podem levar dano. Atualizado via
     * {@link RpgNetworking.MobDamageSettingStatePayload} quando o mestre abre
     * as Settings ou muda a opção. Usado para o botão da tela de configurações
     * refletir o estado real do servidor.
     */
    public static volatile boolean mobsCanBeDamaged = false;

    /**
     * Clima atual do mundo conhecido pelo cliente (0=sol, 1=chuva,
     * 2=tempestade). Atualizado via {@link RpgNetworking.WeatherStatePayload}
     * quando o mestre abre as Settings ou muda o clima. Usado para o botão da
     * tela de configurações refletir o clima real do servidor.
     */
    public static volatile int weatherState = 0;

    /**
     * Auras de limite de movimentação ativas (círculos azuis no chão).
     * Atualizado via {@link RpgNetworking.AuraStatePayload} quando o mestre
     * seleciona um monstro ou o modo/turno muda. Renderizado pelo
     * {@link AuraRenderer}.
     */
    public static volatile List<RpgNetworking.AuraStatePayload.AuraData> auras = List.of();

    /** Contador para enviar o hover (highlight) periodicamente. */
    private static int hoverTickCounter = 0;

    /** Última entidade sob o crosshair enviada (para enviar só na mudança). */
    private static int lastHoveredId = -1;

    /**
     * ID da entidade que o JOGADOR LOCAL está mirando (ou -1). Usado pelo
     * {@code EntityRendererMixin} para renderizar o contorno do highlight
     * apenas na tela de quem está com o mouse em cima do mob — o efeito
     * Glowing vanilla foi removido porque era global (todos viam o contorno
     * do mob hoverado por qualquer jogador).
     */
    public static int getHoveredEntityId() {
        // Fora do modo COMBATE nao existe hover: o EntityRendererMixin usa
        // este id para desenhar o contorno, entao ele e zerado aqui para o
        // contorno sumir no mesmo tick da troca de modo.
        return isCombatMode() ? lastHoveredId : -1;
    }

    /**
     * Ids de entidade que devem aparecer com contorno para ESTE jogador por
     * causa de uma Ficha de Ameaca na mao (subtask do Bug C). Preenchido pelo
     * servidor via {@link RpgNetworking.SheetHighlightPayload}; consultado no
     * render pelo {@code EntityRendererMixin}.
     *
     * <p>Vazio = nada destacado, que e o estado normal (e o que o servidor manda
     * quando a ficha e guardada).
     */
    public static volatile Set<Integer> sheetHighlightIds = Set.of();

    /** Esta entidade deve aparecer com contorno por causa de uma ficha na mao? */
    public static boolean isSheetHighlighted(int entityId) {
        return sheetHighlightIds.contains(entityId);
    }

    /**
     * O jogador local esta segurando uma Ficha de Ameaca em alguma das maos?
     *
     * <p>Com a ficha na mao o contorno de mira (hover) e suspenso: quem manda no
     * destaque passa a ser o mob vinculado a ficha, e nao o que a mira aponta.
     */
    public static boolean holdsThreatSheet(Player player) {
        return player != null
                && (ModItems.isThreatSheet(player.getMainHandItem())
                        || ModItems.isThreatSheet(player.getOffhandItem()));
    }

    /**
     * Alcance (em blocos) do highlight para este jogador, calculado no servidor
     * a partir da própria ficha. Zero desativa o hover (mestre e jogador sem
     * ficha). Atualizado via {@link RpgNetworking.HoverConfigPayload}.
     */
    public static volatile int hoverMaxDistance = 0;

    /**
     * Limpa o estado que sobrevive entre conexoes.
     *
     * <p>{@link #downedPlayers} e estatico e guarda UUIDs, entao sem isto ele
     * cresceria a cada entrada/saida e, pior, poderia conter o UUID de um
     * jogador que ja saiu: numa reconexao em outro mundo, o
     * {@code ClientPlayerPoseMixin} prenderia a pose de alguem que nao esta
     * mais deitado. O JOIN reenvia o retrato do servidor, entao limpar aqui
     * apenas garante que o estado comeca zerado.
     */
    private static void registerConnectionCleanup() {
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            downedPlayers.clear();
            downed = false;
            // Zera tambem o estado de trava: sem isto, quem desconectou travado
            // e reconecta ve `locked` ainda true no primeiro tick, e o
            // SpectatorCameraController le isso como "chegou o meu turno" e
            // derruba a camera livre sem o jogador ter ganho turno.
            locked = false;
            activePlayerUuid = "";
            // O papel de Mestre tambem e estado do mundo anterior: so o
            // servidor sabe quem e o Mestre, e ele reenvia no JOIN.
            isMaster = false;
            // -1 e sentinela de "sem sessao": o SpectatorCameraController compara
            // este ordinal com o anterior para saber se o turno comecou ou o modo
            // da sessao mudou. Zerar aqui faria o JOIN parecer troca de turno.
            gameModeOrdinal = -1;
            auras = List.of();
            lastHoveredId = -1;
            hoverMaxDistance = 0;
            wasUseDown = false;
            // O destaque de ficha e estado do mundo que esta saindo: no mundo novo
            // os ids de entidade sao outros, e manter a lista antiga destacaria a
            // entidade errada ate o servidor mandar a nova.
            sheetHighlightIds = Set.of();
            dayNightCycleEnabled = true;
            playersCanBreakBlocks = false;
            playersCanPlaceBlocks = false;
            maxMasters = 1;
            mobsCanSpawn = true;
            mobsCanBeDamaged = false;
            weatherState = 0;
            // O modelo da ficha tambem e estado do servidor anterior. Sem isto,
            // quem sai de um mundo e entra em outro ve os rotulos, atributos e
            // pericias do mundo anterior ate o payload do JOIN chegar -- e se o
            // mundo novo nao tem Sheet Editor, o JOIN nao mandaria nada.
            SheetModelHolder.set(SheetModel.defaults());
            // Trancas e a flag de Mestre tambem sao estado do mundo anterior. Sem
            // isto, um Mestre que sai de um mundo onde havia trancas e entra em
            // outro ve a aura do mundo anterior ate o payload do JOIN chegar.
            BlockLockAura.clear();
            // O rascunho e as marcas de nome pendente do Sheet Editor sao estado
            // do MESMO mundo, e sao estaticos (a tela e remontada a cada
            // abertura do item, e o texto digitado precisa sobreviver a uma
            // troca de tela). Zerar so o holder deixava o rascunho do mundo que
            // esta saindo vivo: no mundo B o takeDraft() devolveria o modelo de A
            // com o baseline de B, a tela abriria com "unsaved changes" e
            // rotulos de A, e um Salvar gravaria o modelo de A no
            // SheetModelStore de B. O par e apagado junto, e junto com o holder.
            SheetEditorScreen.discardTransientState();
            // Os rascunhos das fichas de ameaca tambem sao estado do mundo que esta
            // saindo (07/10/2026): o rascunho de A nao pode marcar a lista de B.
            ThreatSheetClientState.clearDrafts();
            SpectatorCameraController.reset();
        });

        // Cair e voltar troca a entidade do cliente (e trocar de dimensão também). A câmera
        // re-arma por conta própria: `SpectatorCameraController.tick` compara o id da
        // entidade a cada quadro. NÃO registre aqui um evento para isso — a Fabric API
        // 0.141.6 deste projeto não tem evento de "o jogador do cliente foi trocado"
        // (só existe o `ServerEntityWorldChangeEvents`, que é server-side). Foi esse
        // hook que faltava, e a ausência dele é a causa do bug de 05/10/2026.
    }

    @Override
    public void onInitializeClient() {
        LOGGER.info("[TabletopRPG-Client] onInitializeClient() started.");

        // Fora do try das teclas: se a categoria falhasse ali, o catch mascararia
        // a excecao e as duas teclas ficariam nulas.
        if (rpgCategory == null) {
            rpgCategory = KeyMapping.Category.register(
                    Identifier.fromNamespaceAndPath("tabletop-rpg", "rpg"));
        }

        try {
            rpgMenuKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.tabletoprpg.menu",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_R,
                rpgCategory
            ));
            LOGGER.info("[TabletopRPG-Client] Keybinding registered successfully: {}", rpgMenuKey.getName());

            rpgCameraModeKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.tabletoprpg.camera_mode",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_V,
                rpgCategory
            ));
            LOGGER.info("[TabletopRPG-Client] Camera mode keybinding registered successfully: {}", rpgCameraModeKey.getName());

            // Tecla do Mestre: liga/desliga o modo de câmera de espectador.
            rpgSpectatorKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.tabletoprpg.spectator",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_B,
                rpgCategory
            ));
            LOGGER.info("[TabletopRPG-Client] Spectator keybinding registered successfully: {}", rpgSpectatorKey.getName());
        } catch (Throwable t) {
            LOGGER.error("[TabletopRPG-Client] FAILED to register keybinding!", t);
        }

        registerNetworking();

        // Janela de iniciativa na HUD (03/11/2026). Fica depois dos elementos
        // vanilla e so desenha quando o interruptor "Mostrar iniciativas" esta
        // ligado; arrastar/redimensionar/fechar acontecem na InitiativeHudScreen.
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("tabletop-rpg", "initiative_hud"),
                (graphics, delta) -> InitiativeHud.render(graphics));
        registerConnectionCleanup();
        // Sem esta chamada nao existe passe de desenho: o estado das trancas chega
        // no cliente e ninguem le, entao a aura nunca aparece.
        BlockLockAura.register();
        AuraRenderer.register();

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            // Atualiza a câmera de espectador (carrossel + modos de câmera).
            SpectatorCameraController.tick(client);

            // Envia o hover (entidade sob o crosshair) para o highlight Glowing.
            tickHover(client);
            tickRemoteChestOpen(client);

            if (rpgMenuKey == null) {
                return;
            }
            while (rpgMenuKey.consumeClick()) {
                // Pede os dados da sessão ao servidor; quando o servidor responder
                // com MenuDataPayload, o menu é aberto com as informações corretas.
                if (client.player != null && client.getConnection() != null) {
                    LOGGER.info("[TabletopRPG] Tecla R pressionada -> enviando MenuRequestPayload.");
                    ClientPlayNetworking.send(new RpgNetworking.MenuRequestPayload());
                } else {
                    LOGGER.warn("[TabletopRPG] Tecla R pressionada, mas sem jogador/conexão válida.");
                }
            }

            // Tecla V: cicla o modo de câmera de espectador (funciona travado
            // ou não — o modo persiste como preferência).
            if (rpgCameraModeKey != null) {
                while (rpgCameraModeKey.consumeClick()) {
                    SpectatorCameraController.cycleMode();
                }
            }

            // Tecla do Mestre: liga/desliga o modo de câmera de espectador.
            // O jogador travado não precisa dela (a câmera dele liga sozinha
            // quando o turno é de outra pessoa); o Mestre nunca é travado pelo
            // servidor, então é esta tecla que o coloca no mesmo modo.
            if (rpgSpectatorKey != null) {
                while (rpgSpectatorKey.consumeClick()) {
                    SpectatorCameraController.toggleMasterSpectator();
                }
            }
        });

        LOGGER.info("[TabletopRPG-Client] onInitializeClient() finished.");
    }

    private void registerNetworking() {
        // Resposta do servidor com os dados da sessão -> abre o menu.
        InitiativeClientState.register();

        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.MenuDataPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                boolean openMasterList = pendingMasterSessionList && payload.isMaster();
                pendingMasterSessionList = false;
                if (context.client().player == null) {
                    LOGGER.warn("[TabletopRPG] MenuDataPayload recebido, mas sem jogador no cliente.");
                    return;
                }
                LOGGER.info("[TabletopRPG] MenuDataPayload recebido -> abrindo tela de sessao.");
                // O menu sabe se quem abriu e o Mestre: e uma das fontes da
                // flag local (a outra e o retrato das trancas, no JOIN).
                // A flag e sempre atualizada, mas a tela so e trocada se for o
                // menu, a porta de sessao, a lista ou se nao houver tela: o
                // servidor manda este payload tambem quando o cargo muda, e
                // trocar a tela debaixo do jogador atrapalhava quem estava na
                // iniciativa (03/11/2026).
                isMaster = payload.isMaster();
                Screen current = context.client().screen;
                if (current != null
                        && !(current instanceof RpgMenuScreen)
                        && !(current instanceof SessionGateScreen)
                        && !(current instanceof SessionListScreen)) {
                    return;
                }
                Screen screen;
                if (openMasterList) {
                    screen = new SessionListScreen(null, payload.sessions(), true, true);
                } else if (payload.isMaster() && !payload.hasActiveSession()) {
                    // Mestre sem sessao ativa deve escolher/criar sessao (gate "Iniciar Sessao" ou R).
                    Screen parent = current instanceof SessionListScreen
                            ? ((SessionListScreen) current).getParentScreen()
                            : null;
                    screen = new SessionListScreen(parent, payload.sessions(), true, true);
                } else if (!payload.isMaster()
                        && (payload.masterCount() == 0 || !payload.hasActiveSession() || !payload.memberOfActive())) {
                    screen = new SessionGateScreen(
                        null,
                        payload.masterCount() < payload.maxMasters(),
                        payload.hasActiveSession(),
                        payload.sessions()
                    );
                } else {
                    screen = new RpgMenuScreen(
                        payload.isMaster(),
                        payload.isMyTurn(),
                        payload.sessionName(),
                        payload.modeName(),
                        payload.activePlayerName(),
                        payload.playerNames(),
                        payload.hasActiveSession(),
                        payload.memberOfActive(),
                        payload.sessions(),
                        payload.maxMasters(),
                        payload.masterCount()
                    );
                }
                context.client().setScreen(screen);
            });
        });

        // 27/09/2026, Sheet Editor (primeira fatia): o servidor manda este sinal
        // e o cliente abre a tela. O pacote nao leva dado nenhum ainda — a tela
        // le a lista de pericias do codigo. A checagem de Mestre fica no
        // servidor, entao aqui nao ha (e nao deve haver) outra checagem.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.OpenSheetEditorPayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    if (context.client().player == null) {
                        return;
                    }
                    context.client().setScreen(new SheetEditorScreen());
                }));

        // Pedido do servidor para abrir a tela de atrasar turno (Parte 4,
        // 03/11/2026). O servidor so manda depois de validar modo, coleta e turno.
        ClientPlayNetworking.registerGlobalReceiver(InitiativeSync.OpenDelayPayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    if (context.client().player == null) {
                        return;
                    }
                    context.client().setScreen(new InitiativeDelayScreen(
                            context.client().screen));
                }));

        // Pedido do servidor para abrir o menu de dar turno (04/11/2026). Chega
        // pelo botao "Dar turno" da tela de iniciativa e pelo "Nao" da confirmacao
        // de proximo turno no chat; nos dois casos a tela anterior vira o pai, para
        // o Voltar devolver o jogador aonde ele estava.
        ClientPlayNetworking.registerGlobalReceiver(InitiativeSync.OpenTurnPickerPayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    if (context.client().player == null) {
                        return;
                    }
                    context.client().setScreen(new InitiativeTurnPickerScreen(
                            context.client().screen));
                }));

        // Resposta do `/rpg preset create` quando o comando entrega o item fora da tela
        // (01/10/2026). A tela nova nao usa mais este caminho -- ela manda o
        // PresetSavePayload e recebe o PresetResultPayload -- mas o receptor fica:
        // o payload continua registrado no servidor, e sem receptor um cliente com
        // versao diferente derrubaria a conexao ao receber a resposta.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.PresetCreateResultPayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    if (payload.ok() && context.client().player != null && payload.message() != null) {
                        context.client().player.displayClientMessage(
                                Component.translatable("message.tabletoprpg.preset_prefix", payload.message()), false);
                    }
                }));

        // --- tela de Presets (01/10/2026) ---
        //
        // Tres pacotes, e todos eles precisam recarregar a lista: a seta muda a
        // ordem, o Del apaga e o Save cria ou edita. Sem recarregar, a tela
        // mostraria o estado antigo depois de cada acao e a jogadora teria que
        // fechar e abrir para ver o resultado.
        //
        // <b>Por que logar (02/10/2026):</b> nenhuma linha de log existe aqui, e sem
        // elas o `runClient.log` mostra a sessao inteira sem nenhuma prova de que a
        // tela chegou a ser aberta. Isso deixa um bug de tela -- layout estourado,
        // codec furado -- indistinguivel de uma sessao em que ninguem clicou no
        // botao. O log responde a pergunta sem depender da memoria de quem testou.

        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.PresetListPayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    LOGGER.info("[TabletopRPG] PresetListPayload recebido: {} preset(s)."
                            + " Tela de Presets aberta? {}",
                            payload.presets().size(),
                            context.client().screen instanceof PresetsScreen);
                    if (context.client().screen instanceof PresetsScreen presetsScreen) {
                        presetsScreen.applyResult(true, "", payload.presets(), payload.sharedKeys());
                    }
                }));

        // 02/10/2026: fichas de ameaça do Mestre. A lista vira SEMPRE em
        // ThreatSheetClientState (inclusive quando a tela da ficha é que está aberta, e
        // não a lista), e depois é entregue a quem estiver em tela.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.ThreatSheetListPayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    ThreatSheetClientState.setSheets(payload.sheets());
                    if (context.client().screen instanceof ThreatSheetsScreen list) {
                        list.applyList();
                    } else if (context.client().screen instanceof ThreatSheetScreen sheet) {
                        sheet.applyList(payload.sheets());
                    }
                }));

        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.ThreatSheetResultPayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    ThreatSheetClientState.setSheets(payload.sheets());
                    ThreatSheetClientState.setStatus(payload.message());
                    if (context.client().screen instanceof ThreatSheetsScreen list) {
                        list.applyResult(payload.ok(), payload.message(), payload.sheets(),
                                payload.createdName());
                    } else if (context.client().screen instanceof ThreatSheetScreen sheet) {
                        sheet.applyResult(payload.ok(), payload.message(), payload.sheets(),
                                payload.createdName());
                    }
                }));

        // Clique no ar com a ficha na mao: abre a ficha em modo de ATUALIZAR. E o unico
        // caminho que abre a ficha sem passar pelo menu, entao precisa tratar a tela
        // que estiver aberta: recomecar de onde o Mestre estava e o comportamento
        // normal de um botao.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.ThreatSheetOpenPayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    com.pedro.tabletoprpg.ThreatSheet sheet = payload.sheet();
                    context.client().setScreen(new ThreatSheetScreen(
                            context.client().screen, sheet, sheet.identity().name(), true));
                }));

        // 02/10/2026: o Diario. Um unico pacote traz o diario inteiro, e o receptor decide
        // o que fazer com ele antes de falar com a tela.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.DiaryStatePayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    if (payload.version() != RpgNetworking.DiaryStatePayload.LAYOUT_VERSION) {
                        // Layout de outra versao do mod (problema 3, autorizado 07/10/2026):
                        // nao aplicar estado nenhum e avisar em vez de corromper o diario.
                        LOGGER.error("[TabletopRPG] DiaryStatePayload em layout {} mas este "
                                + "cliente entende o layout {}: servidor e cliente estao com "
                                + "versoes diferentes do mod. O diario nao foi aplicado.",
                                payload.version(),
                                RpgNetworking.DiaryStatePayload.LAYOUT_VERSION);
                        if (context.client().player != null) {
                            context.client().player.displayClientMessage(Component.literal(
                                    "§c[Diario] §eEste mod recebeu o diario no formato "
                                            + payload.version()
                                            + " e so conhece o formato "
                                            + RpgNetworking.DiaryStatePayload.LAYOUT_VERSION
                                            + ". Instale a mesma versao do mod no servidor e no "
                                            + "cliente."),
                                    false);
                        }
                        return;
                    }
                    LOGGER.info("[TabletopRPG] DiaryStatePayload recebido: {} anotacoes, "
                            + "reverter={} foco={} tela={}",
                            payload.entries().size(), payload.canUndo(), payload.focusId(),
                            context.client().screen);
                    net.minecraft.client.Minecraft mc = context.client();
                    if (payload.focusId() != 0) {
                        // Uma subsecao acabou de nascer: a tela nova e a PAGINA dela, ja com o
                        // titulo numerado e a descricao em branco (que e o que a jogadora
                        // pediu para a Tela 3). Abrir a partir do `focusId` e o unico jeito
                        // seguro: o id e do servidor, e a tela nao tem como deduzi-lo.
                        //
                        // O `parentScreen` vem da tela que estava ABERTA, e nao de um campo
                        // guardado aqui: a Tela 3 nao tem como saber de onde o diario veio
                        // sozinha, e sem repassar o menu o `Esc` dela jogava a jogadora no
                        // jogo em vez de voltar ao menu. (02/10/2026)
                        Screen origin = mc.screen instanceof DiaryScreenBase diary
                                ? diary.originScreen()
                                : null;
                        mc.setScreen(new DiaryNodeScreen(payload.focusId(), payload.entries(), origin));
                    } else if (mc.screen instanceof DiaryScreenBase diary) {
                        diary.applyState(payload.entries(), payload.canUndo(), payload.pendingIds());
                    }
                }));

        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.PresetResultPayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    boolean screenOpen = context.client().screen instanceof PresetsScreen;
                    // O ok=false e o que interessa no log: e o save recusado por nome
                    // duplicado, cor invalida ou formula que o DiceFormula nao
                    // reconhece. Sem esta linha, uma recusa e uma tela parada sao a
                    // mesma coisa no log.
                    LOGGER.info("[TabletopRPG] PresetResultPayload: ok={} msg=\"{}\" tela={}",
                            payload.ok(), payload.message(), screenOpen);
                    if (screenOpen) {
                        PresetsScreen presetsScreen = (PresetsScreen) context.client().screen;
                        // Tela aberta: a resposta aparece na propria linha de status.
                        // Mandar tambem para o chat mostraria a mesma frase duas vezes
                        // -- uma na tela que a jogadora esta olhando e outra no log.
                        presetsScreen.applyResult(payload.ok(), payload.message(), payload.presets(),
                                payload.sharedKeys());
                    } else if (context.client().player != null
                            && payload.message() != null && !payload.message().isEmpty()) {
                        // Sem tela (a jogadora fechou no meio do caminho): o aviso vai
                        // so para o chat, senao a recusa sumiria sem ela ver.
                        context.client().player.displayClientMessage(
                                Component.translatable("message.tabletoprpg.preset_prefix", payload.message()), false);
                    }
                }));

        // O MODELO global da ficha. Vem no JOIN e de novo depois de cada edicao
        // do Mestre. Trocar o modelo muda quantos campos a ficha tem, entao
        // qualquer tela de ficha que ja esteja aberta precisa ser remontada:
        // sem isso ela ficaria mostrando a lista antiga (ou, pior, um
        // NullPointerException em um indice que o modelo antigo nao tinha).
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.SheetModelPayload.TYPE,
                (payload, context) -> context.client().execute(() -> {
                    SheetModelHolder.set(payload.model());
                    if (context.client().screen instanceof SheetEditorScreen editor) {
                        editor.onModelChanged();
                    } else if (context.client().screen instanceof StatusScreen status) {
                        status.onModelChanged();
                    } else if (context.client().screen instanceof CharacterSheetScreen sheet) {
                        sheet.onModelChanged();
                    }
                }));

        // Estado de "trava" do jogador e modo da sessao -> atualiza os campos.
        // O modo vem no mesmo payload porque a camera precisa dos dois: a trava
        // decide se a camara de espectador liga, e o modo decide se a camera
        // livre pode ser escolhida.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.PlayerLockPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                // A trava do servidor E a trava manual do Mestre (tecla de
                // câmera de espectador) valem para os controles de espectador
                // do cliente (carrossel de cliques e modos de câmera). O
                // Mestre nunca e travado pelo servidor, entao a segunda parte
                // e o que mantem a camera dele ligada quando o servidor
                // reenvia o estado (troca de modo, troca de turno).
                boolean masterSpec = SpectatorCameraController.isMasterSpectator();
                locked = payload.locked() || masterSpec;
                spectatorControls = masterSpec || (payload.locked() && payload.spectatorControls());
                // Indice invalido cai em Livre: e' o unico modo em que nada
                // fica travado, entao e' o fallback que menos prende o jogador.
                int ordinal = payload.modeOrdinal();
                int previousModeOrdinal = gameModeOrdinal;
                gameModeOrdinal = (ordinal >= 0 && ordinal <= 2) ? ordinal : 0;
                InitiativeClientState.setModeActive(gameModeOrdinal > 0);
                if (previousModeOrdinal >= 0 && previousModeOrdinal != gameModeOrdinal) {
                    Screen screen = Minecraft.getInstance().screen;
                    if (screen instanceof InitiativeScreen || screen instanceof InitiativeHudScreen) {
                        Minecraft.getInstance().setScreen(null);
                    }
                }
                // Log diagnostico (08/10/2026): o repro do carrossel precisa mostrar
                // em que estado (travado/modo) o cliente ficou ao voltar ao servidor.
                LOGGER.info("[TabletopRPG-Client] Lock recebido: locked={} modo={} spec={}.", locked, gameModeOrdinal, spectatorControls);
            });
        });

        // Trancas visiveis -> alimenta a aura do Mestre (ver BlockLockAura).
        // O `isMaster` vem no mesmo payload porque o cliente precisa saber se
        // ELE e o Mestre: e o unico lugar onde essa decisao e feita, e ela e
        // feita no servidor, que e a unica parte que conhece quem e o Mestre.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.BlockLocksPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                // O retrato das trancas chega no JOIN e traz o `isMaster` deste
                // jogador: e a fonte da flag local de Mestre (a outra e o
                // menu da sessao, tecla R).
                isMaster = payload.isMaster();
                BlockLockAura.setState(payload.isMaster(), payload.locks());
            });
        });

        // Estado do ciclo dia/noite -> atualiza o campo e a tela de Settings aberta.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.DayNightCycleStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                dayNightCycleEnabled = payload.enabled();
                if (context.client().screen instanceof RpgSettingsScreen settings) {
                    settings.onCycleStateReceived(payload.enabled());
                }
            });
        });

        // Estado da permissão de quebra de blocos -> atualiza o campo e a tela de Settings aberta.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.BlockBreakSettingStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                playersCanBreakBlocks = payload.enabled();
                if (context.client().screen instanceof RpgSettingsScreen settings) {
                    settings.onBlockBreakSettingReceived(payload.enabled());
                }
            });
        });

        // Estado da permissão de colocação de blocos -> atualiza o campo e a tela de Settings aberta.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.PlaceBlockSettingStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                playersCanPlaceBlocks = payload.enabled();
                if (context.client().screen instanceof RpgSettingsScreen settings) {
                    settings.onPlaceBlockSettingReceived(payload.enabled());
                }
            });
        });

        // Clima atual do mundo -> atualiza o campo e a tela de Settings aberta.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.WeatherStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                weatherState = payload.weather();
                if (context.client().screen instanceof RpgSettingsScreen settings) {
                    settings.onWeatherStateReceived(payload.weather());
                }
            });
        });

        // Limite de mestres -> atualiza o campo e a tela de Settings aberta.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.MaxMastersSettingStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                maxMasters = payload.value();
                if (context.client().screen instanceof RpgSettingsScreen settings) {
                    settings.onMaxMastersSettingReceived(payload.value());
                }
            });
        });

        // Spawn de mobs -> atualiza o campo e a tela de Settings aberta.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.MobSpawnSettingStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                mobsCanSpawn = payload.enabled();
                if (context.client().screen instanceof RpgSettingsScreen settings) {
                    settings.onMobSpawnSettingReceived(payload.enabled());
                }
            });
        });

        // Dano nos mobs -> atualiza o campo e a tela de Settings aberta.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.MobDamageSettingStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                mobsCanBeDamaged = payload.enabled();
                if (context.client().screen instanceof RpgSettingsScreen settings) {
                    settings.onMobDamageSettingReceived(payload.enabled());
                }
            });
        });

        // Estado das auras de limite -> atualiza os círculos renderizados.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.AuraStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                auras = payload.auras();
                LOGGER.info("[TabletopRPG] AuraStatePayload recebido: {} aura(s) -> {}", auras.size(), auras);
            });
        });

        // Distância máxima do highlight -> atualiza o raycast do hover.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.HoverConfigPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                hoverMaxDistance = payload.maxDistance();
            });
        });

        // HUD de ataque: clique no alvo abre a lista de opcoes (itens ou magias).
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.AttackHudOpenPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                context.client().setScreen(new AttackHudScreen(payload.kind(), payload.targetEntityId(),
                        payload.targetName(), payload.options(), payload.details()));
            });
        });

        // Lista de alvos do carrossel de espectador -> atualiza o carrossel.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.SpectatorTargetsPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().player != null) {
                    // Log diagnostico (08/10/2026): tamanho bruto recebido do servidor.
                    LOGGER.info("[TabletopRPG-Client] SpectatorTargets recebidos: {} alvos (brutos).",
                            payload.targets().size());
                    SpectatorCameraController.setServerTargets(payload.targets(), context.client().player.getId());
                } else {
                    LOGGER.warn("[TabletopRPG-Client] SpectatorTargets descartado: jogador ainda nulo ({} alvos).",
                            payload.targets().size());
                }
            });
        });

        // Ficha na mao -> contorno dos mobs vinculados (subtask do Bug C). O
        // servidor manda a lista (vazia = limpa tudo) so para quem tem a ficha.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.SheetHighlightPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                sheetHighlightIds = Set.copyOf(payload.entityIds());
                LOGGER.info("[TabletopRPG-Client] SheetHighlight recebido: {} entidade(s) -> {}",
                        payload.entityIds().size(), payload.entityIds());
            });
        });

        // Mob deitado voltou de pe: o deathTime nao e sincronizado, entao o cliente
        // zera o contador do mob (senao ele continuaria girado e vermelho).
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.DownedResetPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().level != null
                        && context.client().level.getEntity(payload.entityId()) instanceof LivingEntity living) {
                    living.deathTime = 0;
                }
            });
        });

        // Ataque resolvido pelo Mestre: avanco/retorno visual + flash/som no contato.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.AttackLungePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> AttackLungeAnimator.start(
                    payload.attackerEntityId(), payload.targetEntityId(), payload.hit()));
        });

        // Jogador ativo (turno) -> usado pela regra "espectado no turno =
        // mouse do espectador" na câmera 3ª pessoa.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.ActivePlayerPayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                activePlayerUuid = payload.activePlayerUuid();
            });
        });

        // Estado "deitado" (HP da ficha <= 0).
        // Chega para TODOS os clientes (ver DownedStatePayload), entao o
        // receptor mantem um conjunto com quem esta deitado -- e nao so uma
        // flag local, que so serviria para o proprio jogador.
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.DownedStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                UUID id = payload.playerId();
                if (id == null) {
                    return;
                }
                if (payload.downed()) {
                    downedPlayers.add(id);
                } else {
                    downedPlayers.remove(id);
                }
                // A flag local continua existindo porque o bloqueio de
                // movimento (LocalPlayerMixin) so interessa ao proprio jogador.
                Minecraft client = context.client();
                if (client.player != null && id.equals(client.player.getUUID())) {
                    downed = payload.downed();
                }
            });        });

        // Ficha do personagem -> preenche/atualiza a tela de ficha, se estiver
        // aberta. É por aqui que a edição fica "ao vivo": quando o mestre altera
        // a ficha de um jogador, o cliente daquele jogador recebe este payload e
        // a tela dele se atualiza sozinha (e vice-versa).
        ClientPlayNetworking.registerGlobalReceiver(RpgNetworking.SheetStatePayload.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().screen instanceof CharacterSheetScreen sheet) {
                    sheet.onSheetState(payload);
                }
            });
        });
    }

    /**
     * Pede ao servidor a ficha de um jogador. {@code targetName} vazio pede a
     * própria ficha; o nome de outro jogador só funciona para o mestre (a
     * permissão é conferida no servidor).
     */
    public static void requestSheet(String targetName) {
        if (Minecraft.getInstance().getConnection() == null) {
            return; // fora de um mundo (menu principal/loading)
        }
        String name = targetName == null ? "" : targetName.trim();
        // O codec aceita no máximo 64 caracteres (stringUtf8(64)); um nome
        // maior derrubaria a codificação do pacote, então corta aqui.
        if (name.length() > 64) {
            name = name.substring(0, 64);
        }
        ClientPlayNetworking.send(new RpgNetworking.SheetQueryPayload(name));
    }

    /**
     * Clique direito remoto para abrir container (item 2 aprovado).
     *
     * <p>Cliente envia apenas o pedido no edge do clique; servidor valida sessao,
     * cargo de Mestre, alvo, lock/permissoes e abre o menu.
     */
    private static void tickRemoteChestOpen(Minecraft client) {
        boolean useDown = client.options != null && client.options.keyUse.isDown();
        boolean clicked = useDown && !wasUseDown;
        wasUseDown = useDown;
        if (!clicked) {
            return;
        }
        if (client.getConnection() == null || client.player == null || client.level == null) {
            return;
        }
        if (client.screen != null || !isMaster) {
            return;
        }
        if (!client.player.getMainHandItem().isEmpty()) {
            return;
        }
        // Raycast proprio ate 24 blocos: o hitResult vanilla fica limitado ao alcance de interacao.
        net.minecraft.world.phys.Vec3 eye = client.player.getEyePosition();
        net.minecraft.world.phys.Vec3 end = eye.add(client.player.getLookAngle().scale(24.0));
        BlockHitResult blockHit = client.level.clip(new ClipContext(
                eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, client.player));
        if (blockHit.getType() != HitResult.Type.BLOCK) {
            return;
        }
        ClientPlayNetworking.send(new RpgNetworking.OpenChestRequestPayload());
    }

    public enum AttackRangeMode { NONE, MELEE, RANGED, MAGIC }

    public static AttackRangeMode getHeldAttackMode(Player player) {
        if (player == null) return AttackRangeMode.NONE;
        var stack = player.getMainHandItem();
        if (ModItems.isMeleeAttack(stack)) return AttackRangeMode.MELEE;
        if (ModItems.isRangedAttack(stack)) return AttackRangeMode.RANGED;
        if (ModItems.isMagicAttack(stack)) return AttackRangeMode.MAGIC;
        return AttackRangeMode.NONE;
    }

    public static double getAttackRangeForMode(AttackRangeMode mode) {
        return switch (mode) {
            case MELEE -> 1.6D;
            case RANGED, MAGIC -> Math.max(0, hoverMaxDistance);
            case NONE -> 0.0D;
        };
    }

    /**
     * Detecta a entidade sob o crosshair e envia hover ao servidor.
     * Em combate com item de ataque, o glow local usa o alcance do ataque:
     * melee adjacente; ranged/magic = deslocamento (hoverMaxDistance).
     */
    /**
     * Entidade sob a mira usando o alcance do item de combate, sem efeitos
     * colaterais. Tambem usado no clique: o hover e enviado ao servidor antes
     * do pedido do HUD para que a validacao de alvo nao dependa do tick anterior.
     */
    public static int findHoveredAttackEntityId(Minecraft client) {
        if (client.level == null || client.player == null) {
            return -1;
        }
        AttackRangeMode attackMode = getHeldAttackMode(client.player);
        double attackRange = getAttackRangeForMode(attackMode);
        boolean hasAttackItem = attackMode != AttackRangeMode.NONE;

        if (!isCombatMode() || SpectatorCameraController.isActive()
                || holdsThreatSheet(client.player) || isMaster) {
            return -1;
        }

        double maxDist = hasAttackItem ? attackRange : hoverMaxDistance;
        if (maxDist <= 0) {
            return -1;
        }

        Camera camera = client.gameRenderer.getMainCamera();
        Vec3 start = camera.position();
        Vec3 look = new Vec3(camera.forwardVector());
        Vec3 end = start.add(look.scale(Math.max(maxDist, 24.0D)));
        AABB box = new AABB(start, end).inflate(1.0);
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(client.player, start, end, box,
                e -> e instanceof LivingEntity && e != client.player, Math.max(maxDist, 24.0D) * Math.max(maxDist, 24.0D));

        if (hit == null) {
            return -1;
        }
        Vec3 hitPoint = hit.getLocation();
        BlockHitResult blockHit = client.level.clip(new ClipContext(
                start, hitPoint, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, client.player));
        if (blockHit.getType() != HitResult.Type.MISS) {
            return -1;
        }
        Entity target = hit.getEntity();
        double dx = client.player.getX() - target.getX();
        double dz = client.player.getZ() - target.getZ();
        double distToTarget = Math.sqrt(dx * dx + dz * dz);
        return distToTarget <= maxDist + 0.001D ? target.getId() : -1;
    }

    private static void tickHover(Minecraft client) {
        if (client.getConnection() == null || client.level == null || client.player == null) {
            return;
        }
        int hoveredId = findHoveredAttackEntityId(client);
        hoverTickCounter++;
        if (hoveredId != lastHoveredId || hoverTickCounter % 20 == 0) {
            lastHoveredId = hoveredId;
            ClientPlayNetworking.send(new RpgNetworking.HoverPayload(hoveredId));
        }
    }
}