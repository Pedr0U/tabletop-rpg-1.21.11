package com.pedro.tabletoprpg.client;

import com.pedro.tabletoprpg.RpgNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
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
    private static final int PANEL_WIDTH = 286;
    private static final int ROW_HEIGHT = 20;

    private final int kind;
    private final int targetEntityId;
    private final String targetName;
    private final List<String> options;
    private final List<String> details;
    private final int selected;
    private final int page;

    public AttackHudScreen(int kind, int targetEntityId, String targetName, List<String> options) {
        this(kind, targetEntityId, targetName, options, List.of(), -1, 0);
    }

    public AttackHudScreen(int kind, int targetEntityId, String targetName, List<String> options, List<String> details) {
        this(kind, targetEntityId, targetName, options, details, -1, 0);
    }

    private AttackHudScreen(int kind, int targetEntityId, String targetName, List<String> options,
                            List<String> details, int selected, int page) {
        super(Component.translatable(titleKey(kind)));
        this.kind = kind;
        this.targetEntityId = targetEntityId;
        this.targetName = targetName == null ? "" : targetName;
        this.options = options == null ? List.of() : List.copyOf(options);
        this.details = details == null ? List.of() : List.copyOf(details);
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

    private static String sectionKey(int kind) {
        return switch (kind) {
            case 1 -> "screen.tabletoprpg.attack_hud.section.ranged";
            case 2 -> "screen.tabletoprpg.attack_hud.section.magic";
            default -> "screen.tabletoprpg.attack_hud.section.melee";
        };
    }

    private int panelHeight() {
        int rows = Math.min(ROWS_PER_PAGE, Math.max(1, options.size()));
        return 122 + rows * ROW_HEIGHT;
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
            String label = (selected == index ? "> " : "  ") + trim(options.get(index), 34);
            addRenderableWidget(Button.builder(Component.literal(label), b -> reopen(finalIndex, page))
                    .bounds(rowX, y + 64 + row * ROW_HEIGHT, rowWidth, 18)
                    .build());
        }

        int footerY = y + 64 + ROWS_PER_PAGE * ROW_HEIGHT + 6;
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
        this.minecraft.setScreen(new AttackHudScreen(kind, targetEntityId, targetName, options, details, newSelected, newPage));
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
                this.width / 2, y + 24, 0xB0B0B0);
        graphics.drawCenteredString(this.font,
                Component.translatable("screen.tabletoprpg.attack_hud.subtitle"),
                this.width / 2, y + 36, 0x9A9A9A);
        graphics.drawString(this.font,
                Component.translatable(sectionKey(kind)), x + 18, y + 52, 0x8FD3FF, false);
        if (options.isEmpty()) {
            graphics.drawCenteredString(this.font,
                    Component.translatable(kind == 2
                            ? "message.tabletoprpg.combat.no_spells"
                            : "message.tabletoprpg.combat.no_items"),
                    this.width / 2, y + 80, 0xFF7777);
        }
        renderTooltipForHovered(graphics, mouseX, mouseY, x, y);
    }

    private void renderTooltipForHovered(GuiGraphics graphics, int mouseX, int mouseY, int x, int y) {
        int first = page * ROWS_PER_PAGE;
        int rowX = x + 18;
        int rowWidth = PANEL_WIDTH - 36;
        for (int row = 0; row < ROWS_PER_PAGE; row++) {
            int index = first + row;
            if (index >= options.size()) break;
            int top = y + 64 + row * ROW_HEIGHT;
            if (mouseX >= rowX && mouseX < rowX + rowWidth && mouseY >= top && mouseY < top + 18) {
                List<Component> tooltip = tooltipFor(index);
                if (!tooltip.isEmpty()) {
                    graphics.setTooltipForNextFrame(this.font, tooltip, java.util.Optional.empty(), mouseX, mouseY);
                }
                return;
            }
        }
    }

    private List<Component> tooltipFor(int index) {
        List<Component> lines = new ArrayList<>();
        String name = index >= 0 && index < options.size() ? options.get(index) : "";
        if (!name.isBlank()) {
            lines.add(Component.literal(trim(name, 48)));
        }
        String raw = index >= 0 && index < details.size() ? details.get(index) : "";
        if (raw != null && !raw.isBlank()) {
            for (String line : raw.split("\\n")) {
                if (line == null || line.isBlank()) continue;
                addWrapped(lines, line.trim(), 42, 6);
            }
        }
        return lines;
    }

    private static void addWrapped(List<Component> out, String text, int maxChars, int maxLines) {
        String remaining = text == null ? "" : text.trim();
        int count = 0;
        while (!remaining.isEmpty() && count < maxLines) {
            if (remaining.length() <= maxChars) {
                out.add(Component.literal(remaining));
                return;
            }
            int split = remaining.lastIndexOf(' ', maxChars);
            if (split < Math.max(10, maxChars / 2)) split = maxChars;
            String part = remaining.substring(0, split).trim();
            remaining = remaining.substring(split).trim();
            count++;
            if (count >= maxLines && !remaining.isEmpty()) {
                out.add(Component.literal(trim(part, Math.max(4, maxChars - 3)) + "..."));
                return;
            }
            out.add(Component.literal(part));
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
