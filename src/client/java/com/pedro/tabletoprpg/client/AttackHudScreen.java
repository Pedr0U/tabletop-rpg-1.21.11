package com.pedro.tabletoprpg.client;

import com.pedro.tabletoprpg.RpgNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Pequeno HUD central para declarar um ataque.
 *
 * <p>No cliente apenas escolhemos a opcao; toda validacao (turno, alcance,
 * acao e alvo) continua no servidor. Cancelar nao envia nada e nao consome
 * a acao padrao.
 */
public class AttackHudScreen extends Screen {
    private static final int ROWS_PER_PAGE = 7;
    private static final int PANEL_WIDTH = 246;
    private static final int ROW_HEIGHT = 20;

    private final int kind;
    private final int targetEntityId;
    private final String targetName;
    private final List<String> options;
    private final int selected;
    private final int page;

    public AttackHudScreen(int kind, int targetEntityId, String targetName, List<String> options) {
        this(kind, targetEntityId, targetName, options, -1, 0);
    }

    private AttackHudScreen(int kind, int targetEntityId, String targetName, List<String> options,
                            int selected, int page) {
        super(Component.translatable(titleKey(kind)));
        this.kind = kind;
        this.targetEntityId = targetEntityId;
        this.targetName = targetName == null ? "" : targetName;
        this.options = options == null ? List.of() : List.copyOf(options);
        this.selected = selected;
        this.page = Math.max(0, page);
    }

    private static String titleKey(int kind) {
        return switch (kind) {
            case 1 -> "screen.tabletoprpg.attack_hud.title.ranged";
            case 2 -> "screen.tabletoprpg.attack_hud.title.magic";
            default -> "screen.tabletoprpg.attack_hud.title.melee";
        };
    }

    private static String listKey(int kind) {
        return kind == 2
                ? "screen.tabletoprpg.attack_hud.spells"
                : "screen.tabletoprpg.attack_hud.items";
    }

    private int panelHeight() {
        int rows = Math.min(ROWS_PER_PAGE, Math.max(1, options.size()));
        return 104 + rows * ROW_HEIGHT;
    }

    private int panelX() {
        return (this.width - PANEL_WIDTH) / 2;
    }

    private int panelY() {
        return (this.height - panelHeight()) / 2;
    }

    @Override
    protected void init() {
        int x = panelX();
        int y = panelY();
        int rowX = x + 18;
        int rowWidth = PANEL_WIDTH - 36;
        int first = page * ROWS_PER_PAGE;

        for (int row = 0; row < ROWS_PER_PAGE; row++) {
            int index = first + row;
            if (index >= options.size()) break;
            int finalIndex = index;
            String label = (selected == index ? "> " : "  ") + trim(options.get(index), 30);
            addRenderableWidget(Button.builder(Component.literal(label), b -> reopen(finalIndex, page))
                    .bounds(rowX, y + 46 + row * ROW_HEIGHT, rowWidth, 18)
                    .build());
        }

        int footerY = y + 46 + ROWS_PER_PAGE * ROW_HEIGHT + 6;
        if (options.size() > ROWS_PER_PAGE) {
            addRenderableWidget(Button.builder(Component.translatable("screen.tabletoprpg.attack_hud.prev"),
                    b -> reopen(selected, page - 1))
                    .bounds(x + 18, footerY, 60, 18).build());
            addRenderableWidget(Button.builder(Component.translatable("screen.tabletoprpg.attack_hud.next"),
                    b -> reopen(selected, page + 1))
                    .bounds(x + 84, footerY, 60, 18).build());
            footerY += 22;
        }

        Button use = Button.builder(Component.translatable("screen.tabletoprpg.attack_hud.use"), b -> confirm())
                .bounds(x + 18, footerY, 100, 20).build();
        use.active = selected >= 0;
        addRenderableWidget(use);
        addRenderableWidget(Button.builder(Component.translatable("screen.tabletoprpg.attack_hud.cancel"),
                b -> onClose())
                .bounds(x + PANEL_WIDTH - 118, footerY, 100, 20).build());
    }

    private void reopen(int newSelected, int newPage) {
        if (this.minecraft == null) return;
        this.minecraft.setScreen(new AttackHudScreen(kind, targetEntityId, targetName, options, newSelected, newPage));
    }

    private void confirm() {
        if (this.minecraft == null || selected < 0 || selected >= options.size()) return;
        ClientPlayNetworking.send(new RpgNetworking.AttackHudUsePayload(kind, targetEntityId, selected));
        this.minecraft.setScreen(null);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Sem blur do Screen: em 1.21.11 o blur so pode acontecer uma vez por frame.
        graphics.fill(0, 0, this.width, this.height, 0x99000000);
        int x = panelX();
        int y = panelY();
        int h = panelHeight();
        graphics.fill(x, y, x + PANEL_WIDTH, y + h, 0xE0000000);
        graphics.fill(x, y, x + PANEL_WIDTH, y + 2, 0xFF7A5CFF);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        super.render(graphics, mouseX, mouseY, delta);
        int x = panelX();
        int y = panelY();
        graphics.drawCenteredString(this.font, this.title, this.width / 2, y + 10, 0xFFFFFF);
        graphics.drawCenteredString(this.font,
                Component.translatable("screen.tabletoprpg.attack_hud.target", targetName),
                this.width / 2, y + 26, 0xB0B0B0);
        graphics.drawString(this.font,
                Component.translatable(listKey(kind)), x + 18, y + 36, 0x8FD3FF, false);
        if (options.isEmpty()) {
            graphics.drawCenteredString(this.font,
                    Component.translatable(kind == 2
                            ? "message.tabletoprpg.combat.no_spells"
                            : "message.tabletoprpg.combat.no_items"),
                    this.width / 2, y + 60, 0xFF7777);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static String trim(String value, int max) {
        String text = value == null ? "" : value;
        return text.length() <= max ? text : text.substring(0, max - 1) + "...";
    }
}
