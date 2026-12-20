package com.civitas.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * R66 player-facing banknote preview. The five faces are drawn here as
 * dedicated pixel art; the 16x16 inventory sprites are never enlarged.
 * Selecting a card is local UI state only and sends no action to the server.
 */
public final class BanknoteDetailScreen extends Screen {
    public static final int PANEL_WIDTH = 448;
    public static final int PANEL_HEIGHT = 344;
    public static final int[] DENOMINATIONS = {1, 5, 10, 20, 100};
    public static final String[] THEMES = {"农场", "锯木坊", "矿场", "市场", "市政厅"};
    private static final int GOLD = 0xFFEDC27D;
    private static final int MINT = 0xFF82D9BE;
    private static final int TEXT = 0xFFE6EDE8;
    private static final int MUTED = 0xFFABC0BF;

    private final TownScreen parent;
    private CompoundTag snapshot;
    private int selectedYuan = 100;
    private float scale = 1;
    private int left;
    private int top;

    public BanknoteDetailScreen(TownScreen parent, CompoundTag snapshot) {
        super(Component.literal("城镇金库纸币"));
        this.parent = parent;
        this.snapshot = snapshot;
    }

    /** Keep the preview in sync if a server snapshot arrives while it is open. */
    public void update(CompoundTag snapshot) {
        this.snapshot = snapshot;
        if (parent != null) {
            parent.update(snapshot);
        }
        this.rebuildWidgets();
    }

    public int selectedYuan() {
        return selectedYuan;
    }

    public float uiScale() {
        return scale;
    }

    public int panelLeft() {
        return left;
    }

    public int panelTop() {
        return top;
    }

    public TownScreen parentScreen() {
        return parent;
    }

    public CompoundTag snapshot() {
        return snapshot;
    }

    public void selectForTest(int yuan) {
        for (int denomination : DENOMINATIONS) {
            if (denomination == yuan) {
                selectedYuan = yuan;
                return;
            }
        }
        throw new IllegalArgumentException("unknown denomination " + yuan);
    }

    /** Real item count held in the player's 36 main inventory slots. */
    public int heldCount(int yuan) {
        String itemId = noteId(yuan);
        int total = 0;
        ListTag inventory = snapshot.getList("playerInventory", 10);
        for (int i = 0; i < inventory.size(); i++) {
            CompoundTag entry = inventory.getCompound(i);
            if (itemId.equals(entry.getString("item"))) {
                total += Math.max(0, entry.getInt("count"));
            }
        }
        return total;
    }

    public String heldLabel(int yuan) {
        return "背包持有 " + heldCount(yuan) + " 张";
    }

    public static String themeOf(int yuan) {
        for (int i = 0; i < DENOMINATIONS.length; i++) {
            if (DENOMINATIONS[i] == yuan) {
                return THEMES[i];
            }
        }
        return "";
    }

    public static String noteId(int yuan) {
        return "civitas:note_" + yuan;
    }

    @Override
    protected void init() {
        super.init();
        scale = Math.max(0.01F, Math.min(1F, Math.min((width - 8F) / PANEL_WIDTH,
                (height - 8F) / PANEL_HEIGHT)));
        left = Math.round((width / scale - PANEL_WIDTH) / 2);
        top = Math.round((height / scale - PANEL_HEIGHT) / 2);

        for (int i = 0; i < DENOMINATIONS.length; i++) {
            int yuan = DENOMINATIONS[i];
            int row = i / 3;
            int col = i % 3;
            int x = row == 0 ? left + 6 + col * 148 : left + 80 + (i - 3) * 148;
            int y = top + (row == 0 ? 44 : 164);
            addRenderableWidget(new NoteCard(yuan, x, y, 140, 112));
        }
        addRenderableWidget(new PanelButton(Component.literal("关闭"), b -> onClose())
                .bounds(left + PANEL_WIDTH - 58, top + 5, 50, 18));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        mouseX = (int) (mouseX / scale);
        mouseY = (int) (mouseY / scale);
        graphics.pose().pushPose();
        graphics.pose().scale(scale, scale, 1);
        super.render(graphics, mouseX, mouseY, partialTick);
        drawHeaderFooter(graphics);
        graphics.pose().popPose();
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int r = left + PANEL_WIDTH, b = top + PANEL_HEIGHT;
        graphics.fill(0, 0, (int) (width / scale) + 1, (int) (height / scale) + 1, 0x93060F14);
        graphics.fill(left + 3, top + 4, r + 3, b + 4, 0xA0070E12);
        graphics.fill(left, top, r, b, 0xFFA78150);
        graphics.fill(left + 1, top + 1, r - 1, b - 1, 0xFF14242B);
        graphics.fill(left + 2, top + 2, r - 2, top + 27, 0xFF263E42);
        graphics.fill(left + 9, top + 39, r - 9, top + 41, 0xFF43555A);
        graphics.fill(left + 8, top + 284, r - 8, top + 336, 0xFF20343A);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        return super.mouseClicked(x / scale, y / scale, button);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return super.mouseReleased(x / scale, y / scale, button);
    }

    @Override
    public void onClose() {
        if (minecraft != null && parent != null) {
            minecraft.setScreen(parent);
        } else {
            super.onClose();
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void drawHeaderFooter(GuiGraphics g) {
        g.drawString(font, "§6城镇金库  §f/  纸币详情", left + 12, top + 8, 0xFFFFFF, true);
        g.drawString(font, "点击票面预览  ·  不改变账户余额或背包物品", left + 12, top + 28, MUTED, false);
        int selected = selectedYuan;
        g.drawString(font, "当前预览：§e" + selected + " 元  §7·  " + themeOf(selected)
                + "    §a背包持有 " + heldCount(selected) + " 张", left + 16, top + 291, TEXT, false);
        g.drawString(font, "仅预览：不扣款、不发钞、不改库存。票面用于辨认面额。",
                left + 16, top + 307, MUTED, false);
        g.drawString(font, "1 农场 · 5 锯木坊 · 10 矿场 · 20 市场 · 100 市政厅",
                left + 16, top + 321, GOLD, false);
    }

    private static final class Palette {
        final int dark, border, body, light, ink, accent;

        Palette(int dark, int border, int body, int light, int ink, int accent) {
            this.dark = dark;
            this.border = border;
            this.body = body;
            this.light = light;
            this.ink = ink;
            this.accent = accent;
        }
    }

    private static Palette palette(int yuan) {
        return switch (yuan) {
            case 1 -> new Palette(0xFF0C2B1F, 0xFF2E7D4F, 0xFF3FA66B, 0xFFB7E4B0,
                    0xFFFFF3C4, 0xFFF0C75E);
            case 5 -> new Palette(0xFF3B1E12, 0xFF9A4E23, 0xFFD06A2C, 0xFFFFC58F,
                    0xFFFFF1D6, 0xFFFFD27D);
            case 10 -> new Palette(0xFF12233D, 0xFF3E6A9E, 0xFF5B8EC9, 0xFFC7E4FF,
                    0xFFF4FAFF, 0xFFA9D4FF);
            case 20 -> new Palette(0xFF2A123F, 0xFF6B3FA0, 0xFF9257C8, 0xFFE2C7FF,
                    0xFFFBF2FF, 0xFFFFD86B);
            case 100 -> new Palette(0xFF3A0D0D, 0xFFE0A52B, 0xFFB51E1E, 0xFFFFD37A,
                    0xFFFFF3C4, 0xFFF6C453);
            default -> new Palette(0xFF20242A, 0xFF69737B, 0xFF4A555D, 0xFFB6C2CA,
                    0xFFFFFFFF, 0xFFD8B36A);
        };
    }

    private void drawBanknote(GuiGraphics g, int yuan, int x, int y, int w, int h) {
        Palette p = palette(yuan);
        g.fill(x, y, x + w, y + h, p.dark);
        g.fill(x + 2, y + 2, x + w - 2, y + h - 2, p.border);
        g.fill(x + 4, y + 4, x + w - 4, y + h - 4, p.body);
        g.fill(x + 4, y + 4, x + w - 4, y + 7, p.light);
        g.fill(x + 4, y + h - 8, x + w - 4, y + h - 4, p.light);
        for (int cx : new int[]{x + 4, x + w - 8}) {
            for (int cy : new int[]{y + 4, y + h - 8}) {
                g.fill(cx, cy, cx + 4, cy + 4, p.accent);
            }
        }
        g.fill(x + 8, y + 10, x + w - 8, y + 11, p.light);
        g.fill(x + 8, y + h - 11, x + w - 8, y + h - 10, p.light);
        int motif = 24;
        int mx = x + 10;
        int my = y + (h - motif) / 2;
        g.fill(mx - 1, my - 1, mx + motif + 1, my + motif + 1, p.border);
        g.fill(mx, my, mx + motif, my + motif, p.dark);
        drawMotif(g, yuan, mx, my, p);
        g.drawString(font, "城镇金库", x + 44, y + 6, p.ink, false);
        g.drawString(font, "元", x + w - 16, y + 6, p.ink, false);
        String value = String.valueOf(yuan);
        int textWidth = font.width(value) * 2;
        int tx = x + w - 8 - textWidth;
        int ty = y + (h - 16) / 2 + 2;
        g.pose().pushPose();
        g.pose().translate(tx, ty, 0);
        g.pose().scale(2.0F, 2.0F, 1.0F);
        g.drawString(font, value, 0, 0, p.ink, false);
        g.pose().popPose();
    }

    private static void drawMotif(GuiGraphics g, int yuan, int x, int y, Palette p) {
        switch (yuan) {
            case 1 -> {
                // Green farm: sun, field furrows and a wheat stalk.
                g.fill(x + 17, y + 3, x + 21, y + 7, p.accent);
                g.fill(x + 2, y + 18, x + 22, y + 22, p.body);
                g.fill(x + 3, y + 20, x + 21, y + 21, p.light);
                g.fill(x + 11, y + 4, x + 13, y + 20, p.accent);
                g.fill(x + 7, y + 6, x + 11, y + 8, p.light);
                g.fill(x + 13, y + 9, x + 17, y + 11, p.light);
                g.fill(x + 7, y + 12, x + 11, y + 14, p.light);
            }
            case 5 -> {
                // Copper sawmill: log end with growth rings and a saw blade.
                g.fill(x + 2, y + 8, x + 17, y + 16, p.light);
                g.fill(x + 4, y + 6, x + 15, y + 18, p.accent);
                g.fill(x + 7, y + 9, x + 12, y + 15, p.dark);
                g.fill(x + 9, y + 11, x + 10, y + 13, p.body);
                g.fill(x + 15, y + 3, x + 22, y + 5, p.light);
                g.fill(x + 17, y + 5, x + 19, y + 7, p.light);
                g.fill(x + 19, y + 7, x + 21, y + 9, p.light);
                g.fill(x + 21, y + 9, x + 23, y + 11, p.light);
            }
            case 10 -> {
                // Stone blue mine: pickaxe over stone blocks.
                g.fill(x + 4, y + 17, x + 7, y + 20, p.light);
                g.fill(x + 7, y + 14, x + 10, y + 17, p.light);
                g.fill(x + 10, y + 11, x + 13, y + 14, p.light);
                g.fill(x + 13, y + 8, x + 16, y + 11, p.light);
                g.fill(x + 10, y + 4, x + 20, y + 7, p.accent);
                g.fill(x + 8, y + 5, x + 11, y + 8, p.accent);
                g.fill(x + 19, y + 6, x + 22, y + 12, p.accent);
                g.fill(x + 15, y + 16, x + 21, y + 21, p.body);
                g.fill(x + 17, y + 18, x + 19, y + 20, p.light);
            }
            case 20 -> {
                // Purple market: striped awning, stall and a coin.
                g.fill(x + 3, y + 4, x + 21, y + 8, p.light);
                for (int i = 0; i < 5; i++) {
                    g.fill(x + 4 + i * 4, y + 4, x + 6 + i * 4, y + 8, p.dark);
                }
                g.fill(x + 4, y + 12, x + 20, y + 19, p.body);
                g.fill(x + 4, y + 18, x + 6, y + 22, p.light);
                g.fill(x + 18, y + 18, x + 20, y + 22, p.light);
                g.fill(x + 9, y + 12, x + 15, y + 18, p.accent);
                g.fill(x + 11, y + 14, x + 13, y + 16, p.dark);
            }
            case 100 -> {
                // Vermilion town hall with a gold pediment and columns.
                g.fill(x + 11, y + 2, x + 13, y + 4, p.accent);
                g.fill(x + 8, y + 4, x + 16, y + 6, p.accent);
                g.fill(x + 5, y + 6, x + 19, y + 8, p.accent);
                g.fill(x + 2, y + 8, x + 22, y + 10, p.accent);
                g.fill(x + 4, y + 11, x + 7, y + 19, p.light);
                g.fill(x + 10, y + 11, x + 14, y + 19, p.light);
                g.fill(x + 17, y + 11, x + 20, y + 19, p.light);
                g.fill(x + 11, y + 14, x + 13, y + 19, p.dark);
                g.fill(x + 2, y + 19, x + 22, y + 22, p.accent);
            }
            default -> g.fill(x + 6, y + 6, x + 18, y + 18, p.light);
        }
    }

    private final class NoteCard extends Button {
        private final int yuan;

        NoteCard(int yuan, int x, int y, int width, int height) {
            super(x, y, width, height, Component.literal(yuan + " 元"),
                    b -> selectedYuan = yuan, DEFAULT_NARRATION);
            this.yuan = yuan;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float delta) {
            int x = getX(), y = getY(), w = getWidth(), h = getHeight();
            boolean selected = selectedYuan == yuan;
            boolean hover = active && isHoveredOrFocused();
            g.fill(x, y, x + w, y + h, selected ? GOLD : hover ? 0xFF6B8B86 : 0xFF43555A);
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1,
                    selected ? 0xFF1D3938 : hover ? 0xFF203A40 : 0xFF182A30);
            if (selected) {
                g.fill(x + 3, y + 3, x + w - 3, y + 5, GOLD);
                g.fill(x + 3, y + h - 5, x + w - 3, y + h - 3, GOLD);
            }
            drawBanknote(g, yuan, x + 8, y + 8, w - 16, 54);
            g.drawString(font, yuan + " 元 · " + themeOf(yuan), x + 9, y + 68,
                    selected ? GOLD : TEXT, false);
            g.drawString(font, heldLabel(yuan), x + 9, y + 82,
                    selected ? MINT : MUTED, false);
            g.drawString(font, selected ? "已选中" : "点击预览", x + 9, y + 96,
                    selected ? GOLD : 0xFF78898D, false);
        }
    }

    private final class PanelButton extends Button {
        PanelButton(Component label, OnPress action) {
            super(0, 0, 1, 1, label, action, DEFAULT_NARRATION);
        }

        PanelButton bounds(int x, int y, int w, int h) {
            setRectangle(w, h, x, y);
            return this;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mx, int my, float delta) {
            int x = getX(), y = getY(), r = x + getWidth(), b = y + getHeight();
            boolean hover = active && isHoveredOrFocused();
            g.fill(x, y, r, b, hover ? GOLD : active ? 0xFF446464 : 0xFF27383F);
            g.fill(x + 1, y + 1, r - 1, b - 1, hover ? 0xFF34675F : active ? 0xFF263F44 : 0xFF1B2B32);
            g.drawCenteredString(font, getMessage(), (x + r) / 2, (y + b - 8) / 2,
                    hover ? GOLD : active ? TEXT : 0xFF78898D);
        }
    }
}
