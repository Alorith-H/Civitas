package com.civitas.client;

import com.civitas.entity.CitizenMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/** Draws the backpack and the citizen's hands and armor as real item slots. */
public final class CitizenScreen extends AbstractContainerScreen<CitizenMenu> {
    public CitizenScreen(CitizenMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = 176;
        this.imageHeight = 219;
    }

    @Override
    protected void init() {
        super.init();
        socialButton(0, "送花", "四格内，主手一朵虞美人。满意度 +5，持续一天。");
        socialButton(1, "共餐", "四格内，主手两个面包。双方未饱时各吃一个。");
    }

    private void socialButton(int action, String label, String hint) {
        addRenderableWidget(net.minecraft.client.gui.components.Button.builder(Component.literal(label), b -> {
            if (minecraft.gameMode != null && menu.getCarried().isEmpty())
                minecraft.gameMode.handleInventoryButtonClick(menu.containerId, action);
        }).bounds(leftPos + 8 + action * 82, topPos + 184, 78, 18)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(hint))).build());
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = (this.width - this.imageWidth) / 2;
        int y = (this.height - this.imageHeight) / 2;
        graphics.fill(x, y, x + imageWidth, y + imageHeight, 0xFFBB935B);
        graphics.fill(x + 1, y + 1, x + imageWidth - 1, y + imageHeight - 1, 0xFF15262D);
        graphics.fill(x + 2, y + 2, x + imageWidth - 2, y + 15, 0xFF2D484A);
        graphics.fill(x + 7, y + 74, x + 169, y + 75, 0xFF48605F);
        graphics.fill(x + 7, y + 99, x + 169, y + 100, 0xFF48605F);
        for (var slot : this.menu.slots) {
            int sx = x + slot.x - 1;
            int sy = y + slot.y - 1;
            graphics.fill(sx, sy, sx + 18, sy + 18, slot.y == 78 ? 0xFFCFA867 : 0xFF476463);
            graphics.fill(sx + 1, sy + 1, sx + 17, sy + 17, 0xFF233841);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, font.plainSubstrByWidth(title.getString(), 160), 8, 4, 0xFFFFD788, false);
        String message = switch (menu.feedback()) {
            case 1 -> "已送花，满意度加成持续一天";
            case 2 -> "已共餐，各吃了一个面包";
            case -1 -> "未成功，关闭后查看聊天提示";
            default -> "主手持虞美人或两个面包";
        };
        graphics.drawString(font, menu.getCarried().isEmpty() ? message : "请先放下鼠标上的物品", 8, 205, 0xFFECC07B, false);
        graphics.drawString(font, "装备", 141, 82, 0xFFECC07B, false);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        renderTooltip(graphics, mouseX, mouseY);
    }
}
