package com.civitas.client;

import com.civitas.network.CivitasNetwork;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/** Town management surface. Every item is shown with its real in-game icon. */
public final class TownScreen extends Screen {
    private record Tooltip(int x, int y, Component text) {
    }

    private CompoundTag snapshot;
    private int tab;
    private int proposalPage;
    private int marketPage;
    private int left;
    private int top;
    private int panelWidth;
    private int panelHeight;
    private final List<Tooltip> tooltips = new ArrayList<>();

    public TownScreen(CompoundTag snapshot) {
        super(Component.literal("Civitas"));
        this.snapshot = snapshot;
        int open = snapshot.getInt("openTab");
        if (open >= 0 && open <= 5) {
            this.tab = open;
        }
    }

    public void update(CompoundTag snapshot) {
        this.snapshot = snapshot;
        this.rebuildWidgets();
    }

    private void setTab(int tab) {
        this.tab = tab;
        this.proposalPage = 0;
        this.marketPage = 0;
        this.rebuildWidgets();
    }

    @Override
    protected void init() {
        super.init();
        panelWidth = Math.min(440, width - 24);
        panelHeight = Math.min(344, height - 24);
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;

        int tabY = top + 24;
        String[] labels = {"总览", "提案", "市民", "工作", "市场", "工地"};
        int tabWidth = (panelWidth - 24) / labels.length;
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            addRenderableWidget(Button.builder(Component.literal(labels[i]), b -> setTab(index))
                    .bounds(left + 8 + i * tabWidth, tabY, tabWidth - 3, 20)
                    .build());
        }
        addRenderableWidget(Button.builder(Component.literal("§c关闭"), b -> onClose())
                .bounds(left + panelWidth - 46, top + 4, 40, 18).build());

        switch (tab) {
            case 0 -> initOverview();
            case 1 -> initProposals();
            case 2 -> initCitizens();
            case 3 -> initJobs();
            case 4 -> initMarket();
            case 5 -> initSites();
            default -> {
            }
        }
    }

    private void initOverview() {
        int y = top + panelHeight - 48;
        int x = left + 10;
        boolean member = snapshot.getBoolean("member");
        boolean canManage = snapshot.getBoolean("canManage");
        if (canManage) {
            addRenderableWidget(Button.builder(
                            Component.literal(snapshot.getBoolean("autoApprove") ? "自动审批：开" : "自动审批：关"),
                            b -> sendAction("toggle_auto", "", ""))
                    .bounds(x, y, 92, 18).build());
            x += 97;
        }
        if (!member) {
            addRenderableWidget(Button.builder(Component.literal("登记为市民"), b -> sendAction("join", "", ""))
                    .bounds(x, y, 82, 18).build());
            x += 87;
        }
        addRenderableWidget(Button.builder(Component.literal("领取口粮"), b -> sendAction("eat", "", ""))
                .bounds(x, y, 70, 18).build());
        x += 75;
        addRenderableWidget(Button.builder(Component.literal("存入食物"), b -> sendAction("deposit_food", "", ""))
                .bounds(x, y, 70, 18).build());

        int y2 = y + 22;
        addRenderableWidget(Button.builder(Component.literal("工作一次"), b -> sendAction("work", "", ""))
                .bounds(left + 10, y2, 70, 18).build());
        addRenderableWidget(Button.builder(Component.literal("旅馆+10"), b -> sendAction("innrate", "",
                        String.valueOf(snapshot.getInt("innNightlyRate") + 10)))
                .bounds(left + 292, top + 28, 56, 18).build());
        addRenderableWidget(Button.builder(Component.literal("旅馆-10"), b -> sendAction("innrate", "",
                        String.valueOf(Math.max(1, snapshot.getInt("innNightlyRate") - 10))))
                .bounds(left + 352, top + 28, 56, 18).build());
        addRenderableWidget(Button.builder(Component.literal("升级最近建筑"), b -> sendAction("upgrade", "", ""))
                .bounds(left + 85, y2, 84, 18).build()).active = canManage;
        addRenderableWidget(Button.builder(Component.literal("重铺道路"), b -> sendAction("roads", "", ""))
                .bounds(left + 174, y2, 64, 18).build()).active = canManage;
        addRenderableWidget(Button.builder(Component.literal("刷新"), b -> sendAction("refresh", "", ""))
                .bounds(left + 243, y2, 48, 18).build());
        addRenderableWidget(Button.builder(Component.literal("指南"), b -> {
            if (minecraft != null && minecraft.player != null) {
                minecraft.player.displayClientMessage(Component.literal(
                        "§e真实经济：买地入金库、旅馆可调价、合住与多风格住宅。高等级宅会带动邻居向往升级。"), false);
            }
        }).bounds(left + 296, y2, 40, 18).build());
    }

    private void initProposals() {
        ListTag proposals = snapshot.getList("proposals", 10);
        boolean canManage = snapshot.getBoolean("canManage");
        int perPage = 2;
        int pages = Math.max(1, (proposals.size() + perPage - 1) / perPage);
        proposalPage = Math.max(0, Math.min(proposalPage, pages - 1));
        int start = proposalPage * perPage;
        int end = Math.min(proposals.size(), start + perPage);
        int y = top + 72;
        for (int i = start; i < end; i++) {
            CompoundTag proposal = proposals.getCompound(i);
            String id = proposal.getUUID("id").toString();
            int buttonY = y + 62;
            addRenderableWidget(Button.builder(Component.literal("§a批准"), b -> sendAction("approve", id, ""))
                    .bounds(left + panelWidth - 152, buttonY, 64, 18).build()).active = canManage;
            addRenderableWidget(Button.builder(Component.literal("§c驳回"), b -> sendAction("reject", id, ""))
                    .bounds(left + panelWidth - 82, buttonY, 64, 18).build()).active = canManage;
            y += 94;
        }
        if (pages > 1) {
            int pageY = top + panelHeight - 28;
            addRenderableWidget(Button.builder(Component.literal("上一页"), b -> {
                proposalPage = Math.max(0, proposalPage - 1);
                rebuildWidgets();
            }).bounds(left + 10, pageY, 60, 18).build()).active = proposalPage > 0;
            addRenderableWidget(Button.builder(Component.literal("下一页"), b -> {
                proposalPage = Math.min(pages - 1, proposalPage + 1);
                rebuildWidgets();
            }).bounds(left + 76, pageY, 60, 18).build()).active = proposalPage < pages - 1;
        }
    }

    private void initCitizens() {
        addRenderableWidget(Button.builder(Component.literal("刷新状态"), b -> sendAction("refresh", "", ""))
                .bounds(left + 10, top + panelHeight - 28, 82, 18).build());
    }

    private void initJobs() {
        ListTag jobs = snapshot.getList("jobs", 10);
        boolean member = snapshot.getBoolean("member");
        int y = top + 82;
        for (int i = 0; i < Math.min(6, jobs.size()); i++) {
            CompoundTag job = jobs.getCompound(i);
            String id = job.getString("id");
            int slots = job.getInt("slots");
            addRenderableWidget(Button.builder(Component.literal("接取"), b -> sendAction("job", "", id))
                    .bounds(left + panelWidth - 92, y + 6, 72, 18).build())
                    .active = member && slots > 0;
            y += 36;
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (tab == 5 && minecraft != null && minecraft.player != null
                && minecraft.player.tickCount % 40 == 0) {
            sendAction("refresh", "", "");
        }
    }

    private static String itemLabel(String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        if (id == null) {
            return itemId;
        }
        Item item = BuiltInRegistries.ITEM.get(id);
        if (item == null || item == net.minecraft.world.item.Items.AIR) {
            int slash = itemId.lastIndexOf(':');
            return slash >= 0 ? itemId.substring(slash + 1) : itemId;
        }
        return new ItemStack(item).getHoverName().getString();
    }

    private void initSites() {
        addRenderableWidget(Button.builder(Component.literal("刷新工地"), b -> sendAction("refresh", "", ""))
                .bounds(left + 10, top + panelHeight - 28, 82, 18).build());
    }

    private void renderSites(GuiGraphics graphics) {
        ListTag sites = snapshot.getList("sites", 10);
        int y = top + 52;
        if (sites.isEmpty()) {
            graphics.drawString(font, "§7当前没有在建工地。", left + 12, y, 0xFFFFFF, false);
            return;
        }
        int shown = 0;
        for (int i = 0; i < sites.size() && shown < 2; i++) {
            CompoundTag site = sites.getCompound(i);
            graphics.drawString(font, "§6" + site.getString("name") + " §f" + site.getInt("level") + " 级  "
                    + site.getInt("progress") + "%  §7" + site.getString("status"), left + 12, y, 0xFFFFFF, false);
            y += 12;
            graphics.drawString(font, "§7所有人 " + site.getString("owner"), left + 12, y, 0xFFFFFF, false);
            y += 12;
            String phase = site.getString("phase");
            if (!phase.isEmpty()) {
                graphics.drawString(font, "§e" + font.plainSubstrByWidth(phase, panelWidth - 28), left + 12, y, 0xFFFFFF, false);
                y += 12;
            }
            ListTag workers = site.getList("workers", 10);
            int people = 0;
            for (int w = 0; w < workers.size() && people < 4; w++) {
                CompoundTag worker = workers.getCompound(w);
                String activity = worker.getString("activity");
                if (activity.isEmpty()) {
                    continue;
                }
                graphics.drawString(font, "§f" + worker.getString("name") + "§7[" + worker.getString("job") + "] "
                        + font.plainSubstrByWidth(activity, panelWidth - 120), left + 12, y, 0xFFFFFF, false);
                y += 11;
                people++;
            }
            ListTag mats = site.getList("materials", 10);
            int rows = 0;
            for (int m = 0; m < mats.size() && rows < 5; m++) {
                CompoundTag mat = mats.getCompound(m);
                if (mat.getInt("lack") <= 0) {
                    continue;
                }
                String item = mat.getString("item");
                String label = itemLabel(item);
                graphics.drawString(font, "§c缺 " + label + " " + mat.getInt("lack")
                        + " §7(要 " + mat.getInt("need") + " / 有 " + mat.getInt("have") + ")",
                        left + 12, y, 0xFFFFFF, false);
                y += 11;
                rows++;
            }
            if (rows == 0) {
                graphics.drawString(font, "§a材料已齐，或还没列出清单。", left + 12, y, 0xFFFFFF, false);
                y += 11;
            }
            y += 8;
            shown++;
        }
    }

    private void initMarket() {
        ListTag market = snapshot.getList("market", 10);
        int perPage = 6;
        int pages = Math.max(1, (market.size() + perPage - 1) / perPage);
        marketPage = Math.max(0, Math.min(marketPage, pages - 1));
        int start = marketPage * perPage;
        int end = Math.min(market.size(), start + perPage);
        for (int i = start; i < end; i++) {
            CompoundTag good = market.getCompound(i);
            String item = good.getString("item");
            int row = i - start;
            int x = left + 10 + (row % 2) * (panelWidth / 2);
            int y = top + 82 + (row / 2) * 48;
            addRenderableWidget(Button.builder(Component.literal("买"), b -> sendAction("market_buy", "", item))
                    .bounds(x + 108, y + 10, 40, 18).build());
            addRenderableWidget(Button.builder(Component.literal("卖"), b -> sendAction("market_sell", "", item))
                    .bounds(x + 152, y + 10, 40, 18).build());
        }
        if (pages > 1) {
            int pageY = top + panelHeight - 30;
            addRenderableWidget(Button.builder(Component.literal("上一页"), b -> {
                marketPage = Math.max(0, marketPage - 1);
                rebuildWidgets();
            }).bounds(left + 10, pageY, 60, 18).build()).active = marketPage > 0;
            addRenderableWidget(Button.builder(Component.literal("下一页"), b -> {
                marketPage = Math.min(pages - 1, marketPage + 1);
                rebuildWidgets();
            }).bounds(left + 76, pageY, 60, 18).build()).active = marketPage < pages - 1;
        }
    }

    private void sendAction(String action, String target, String arg) {
        CompoundTag tag = new CompoundTag();
        tag.putString("action", action);
        tag.putString("target", target == null ? "" : target);
        tag.putString("arg", arg == null ? "" : arg);
        CivitasNetwork.sendAction(tag);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_5) {
            setTab(keyCode - GLFW.GLFW_KEY_1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_T && snapshot.getBoolean("canManage")) {
            sendAction("toggle_auto", "", "");
            return true;
        }
        if ((keyCode == GLFW.GLFW_KEY_A || keyCode == GLFW.GLFW_KEY_R) && !snapshot.getList("proposals", 10).isEmpty()) {
            ListTag proposals = snapshot.getList("proposals", 10);
            String id = proposals.getCompound(0).getUUID("id").toString();
            sendAction(keyCode == GLFW.GLFW_KEY_A ? "approve" : "reject", id, "");
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_W) {
            sendAction("work", "", "");
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        tooltips.clear();
        super.render(graphics, mouseX, mouseY, partialTick);
        drawBase(graphics);
        switch (tab) {
            case 0 -> renderOverview(graphics, mouseX, mouseY);
            case 1 -> renderProposals(graphics, mouseX, mouseY);
            case 2 -> renderCitizens(graphics, mouseX, mouseY);
            case 3 -> renderJobs(graphics);
            case 4 -> renderMarket(graphics, mouseX, mouseY);
            case 5 -> renderSites(graphics);
            default -> {
            }
        }
        for (Tooltip tooltip : tooltips) {
            if (mouseX >= tooltip.x() && mouseX < tooltip.x() + 18
                    && mouseY >= tooltip.y() && mouseY < tooltip.y() + 18) {
                graphics.renderTooltip(font, tooltip.text(), mouseX, mouseY);
            }
        }
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xCC090B0D);
        graphics.fill(left, top, left + panelWidth, top + panelHeight, 0xF01B1E22);
        graphics.fill(left, top, left + panelWidth, top + 2, 0xFFFFC85A);
        graphics.fill(left + 8, top + 17, left + panelWidth - 8, top + 18, 0x40FFFFFF);
    }

    private void drawBase(GuiGraphics graphics) {
        String name = snapshot.getString("townName");
        graphics.drawString(font, "§6Civitas §f· " + name, left + 10, top + 7, 0xFFFFFF, true);
        int avgSat = snapshot.getInt("averageSatisfaction");
        String avgTone = avgSat >= 70 ? "§a" : (avgSat >= 40 ? "§e" : "§c");
        graphics.drawString(font, "角色 " + snapshot.getString("role")
                        + "   人口 " + snapshot.getInt("population")
                        + "   成员 " + snapshot.getInt("memberCount")
                        + "   " + avgTone + "满意度 " + avgSat + "/100",
                left + 10, top + 50, 0xFFD9D9D9, false);
    }

    private void renderOverview(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = left + 10;
        int y = top + 64;
        graphics.drawString(font, "§a床位 §f" + snapshot.getInt("bedsUsed") + "/" + snapshot.getInt("housingCapacity")
                + "   §a旅馆 §f" + snapshot.getInt("innNightlyRate") + "元/晚"
                + "   §a食物 §f" + snapshot.getInt("food")
                + "   §a仓库物品 §f" + snapshot.getInt("stockTotal")
                + "   §a木桶 §f" + snapshot.getInt("warehouseBarrels")
                + "   §a工资 §f" + snapshot.getLong("wagesPaid"), x, y, 0xFFFFFF, false);
        y += 11;
        graphics.drawString(font, "§a职业 §f" + snapshot.getString("playerJob")
                + "   §a住所 §f" + snapshot.getString("playerHome")
                + "   §a个人贡献 §f" + snapshot.getLong("playerContribution")
                + "   §a货币 §f" + snapshot.getInt("playerCurrency")
                + " " + snapshot.getString("currencyName"), x, y, 0xFFFFFF, false);
        y += 11;
        graphics.drawString(font, "§a中心 §f" + snapshot.getInt("centerX") + ","
                + snapshot.getInt("centerY") + "," + snapshot.getInt("centerZ")
                + "   §a半径 §f" + snapshot.getInt("radius")
                + "   §a规划 §f" + trim(snapshot.getString("planner"), 42), x, y, 0xB8E986, false);
        y += 14;
        graphics.drawString(font, "§6仓库库存（真实木桶中的物品，悬停查看名称）", x, y, 0xFFFFFF, false);
        y += 13;
        ListTag stock = snapshot.getList("stock", 10);
        if (stock.isEmpty()) {
            graphics.drawString(font, "§7（空）", x + 2, y + 4, 0xAAAAAA, false);
        } else {
            for (int i = 0; i < stock.size() && i < 18; i++) {
                int cx = x + (i % 9) * 19;
                int cy = y + (i / 9) * 19;
                CompoundTag entry = stock.getCompound(i);
                drawItemSlot(graphics, entry.getString("item"), entry.getInt("count"), cx, cy, mouseX, mouseY);
            }
        }
        y += 42;
        graphics.drawString(font, "§6建筑（等级 / 状态 / 岗位 / 库存）", x, y, 0xFFFFFF, false);
        y += 12;
        ListTag buildings = snapshot.getList("buildings", 10);
        int shown = 0;
        for (int i = 0; i < buildings.size() && shown < 5; i++) {
            CompoundTag entry = buildings.getCompound(i);
            String status = entry.getString("status");
            int progress = entry.getInt("progress");
            String suffix = status.contains("建设") || status.contains("升级") ? " " + progress + "%" : "";
            graphics.drawString(font, "§f" + entry.getString("type")
                            + " §eLv." + entry.getInt("level") + "/" + entry.getInt("maxLevel")
                            + " §7[" + status + suffix + "] §8岗位 " + entry.getInt("jobs")
                            + " 物品 " + entry.getInt("stored"),
                    x + 2, y, 0xFFFFFF, false);
            y += 11;
            shown++;
        }
        if (buildings.size() > shown) {
            graphics.drawString(font, "§8……其余 " + (buildings.size() - shown) + " 座建筑", x + 2, y, 0x888888, false);
        }
        drawPlayerInventory(graphics, x, top + panelHeight - 66, mouseX, mouseY);
    }

    private void drawPlayerInventory(GuiGraphics graphics, int x, int y, int mouseX, int mouseY) {
        graphics.drawString(font, "§8玩家背包", x, y, 0x999999, false);
        ListTag inventory = snapshot.getList("playerInventory", 10);
        for (int i = 0; i < inventory.size() && i < 18; i++) {
            CompoundTag entry = inventory.getCompound(i);
            drawItemSlot(graphics, entry.getString("item"), entry.getInt("count"),
                    x + 52 + (i % 9) * 19, y - 4 + (i / 9) * 19, mouseX, mouseY);
        }
    }

    private void renderProposals(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = left + 10;
        int y = top + 68;
        ListTag proposals = snapshot.getList("proposals", 10);
        if (proposals.isEmpty()) {
            graphics.drawString(font, "§7暂无提案。规划者会周期检查住房、食物、矿产、木材与市场缺口。", x, y, 0xBBBBBB, false);
            return;
        }
        int perPage = 2;
        int pages = Math.max(1, (proposals.size() + perPage - 1) / perPage);
        proposalPage = Math.max(0, Math.min(proposalPage, pages - 1));
        int start = proposalPage * perPage;
        int end = Math.min(proposals.size(), start + perPage);
        for (int i = start; i < end; i++) {
            CompoundTag proposal = proposals.getCompound(i);
            graphics.drawString(font, "§6#" + (i + 1) + " §f" + proposal.getString("type")
                            + " §7@ " + proposal.getInt("x") + "," + proposal.getInt("y") + "," + proposal.getInt("z")
                            + " 朝" + proposal.getString("facing"),
                    x, y, 0xFFFFFF, false);
            graphics.drawString(font, "§7" + trim(proposal.getString("reason"), 72), x + 4, y + 12, 0xBBBBBB, false);
            ListTag mats = proposal.getList("materials", 10);
            for (int m = 0; m < mats.size() && m < 10; m++) {
                CompoundTag mat = mats.getCompound(m);
                int have = mat.getInt("have");
                int need = mat.getInt("need");
                drawItemSlot(graphics, mat.getString("item"), need,
                        x + 4 + (m % 10) * 19, y + 25, mouseX, mouseY,
                        Component.literal(mat.getString("item") + "  " + have + "/" + need));
            }
            String materialStatus = proposal.getBoolean("enough")
                    ? "§a材料充足" : "§c缺少 " + proposal.getString("missing");
            graphics.drawString(font, trim(materialStatus, 70), x + 4, y + 49, 0xFFFFFF, false);
            graphics.drawString(font, "§8提案 " + (i + 1) + "/" + proposals.size()
                    + (snapshot.getBoolean("canManage") ? "" : "（无审批权限）"), x + 4, y + 62, 0x777777, false);
            y += 94;
        }
        if (pages > 1) {
            graphics.drawString(font, "§7第 " + (proposalPage + 1) + "/" + pages + " 页", left + 150,
                    top + panelHeight - 24, 0xAAAAAA, false);
        }
    }

    private void renderCitizens(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = left + 10;
        int y = top + 64;
        graphics.drawString(font, "§6市民名册 §7（饥饿/精力/满意/存款，第二行是随身物品栏）", x, y, 0xFFFFFF, false);
        y += 13;
        ListTag citizens = snapshot.getList("citizens", 10);
        if (citizens.isEmpty()) {
            graphics.drawString(font, "§7暂无 NPC 市民。确保住宅有空床并等待迁入。", x, y, 0xAAAAAA, false);
            return;
        }
        for (int i = 0; i < citizens.size() && i < 6; i++) {
            CompoundTag citizen = citizens.getCompound(i);
            int sat = citizen.getInt("satisfaction");
            String satTone = sat >= 70 ? "§a" : (sat >= 40 ? "§e" : "§c");
            graphics.drawString(font, "§f" + citizen.getString("name") + "  §a" + citizen.getString("job")
                    + "  §7饥饿 " + citizen.getInt("hunger")
                    + " 精力 " + citizen.getInt("energy")
                    + " " + satTone + "满意 " + sat
                    + " §7存款 " + citizen.getInt("savings")
                    + "  §8" + trim(citizen.getString("activity"), 28), x, y, 0xFFFFFF, false);
            ListTag inventory = citizen.getList("inventory", 10);
            for (int n = 0; n < inventory.size() && n < 9; n++) {
                CompoundTag item = inventory.getCompound(n);
                drawItemSlot(graphics, item.getString("item"), item.getInt("count"),
                        x + 2 + n * 18, y + 11, mouseX, mouseY);
            }
            String held = citizen.getString("held");
            if (!held.isBlank()) {
                graphics.drawString(font, "§8手持", x + 2 + 9 * 18 + 4, y + 14, 0x999999, false);
                drawItemSlot(graphics, held, 1, x + 2 + 9 * 18 + 26, y + 11, mouseX, mouseY);
            }
            y += 32;
        }
        int memberY = top + panelHeight - 56;
        graphics.drawString(font, "§6玩家成员", x, memberY, 0xFFFFFF, false);
        ListTag members = snapshot.getList("members", 10);
        if (members.isEmpty()) {
            graphics.drawString(font, "§7无", x + 10, memberY + 12, 0xAAAAAA, false);
        } else {
            int line = 0;
            for (int i = 0; i < members.size() && line < 2; i++) {
                CompoundTag member = members.getCompound(i);
                graphics.drawString(font, "§f" + member.getString("name") + " §7" + member.getString("role")
                                + "  职业 " + member.getString("job") + "  贡献 " + member.getLong("contribution"),
                        x + 10, memberY + 12 + line * 11, 0xDDDDDD, false);
                line++;
            }
        }
    }

    private void renderJobs(GuiGraphics graphics) {
        int x = left + 10;
        int y = top + 64;
        graphics.drawString(font, "§6职业与岗位 §7（岗位来自已完工建筑与等级）", x, y, 0xFFFFFF, false);
        y += 15;
        ListTag jobs = snapshot.getList("jobs", 10);
        if (jobs.isEmpty()) {
            graphics.drawString(font, "§7没有职业数据。检查 data/civitas/jobs/*.json。", x, y, 0xAAAAAA, false);
            return;
        }
        for (int i = 0; i < jobs.size() && i < 6; i++) {
            CompoundTag job = jobs.getCompound(i);
            String id = job.getString("id");
            boolean current = snapshot.getString("playerJobId").equals(id);
            graphics.drawString(font, "§f" + job.getString("name") + " §7[" + job.getString("action") + "]"
                    + "  在岗 " + job.getInt("workers") + "/" + job.getInt("slots")
                    + (current ? "  §a← 当前" : ""), x, y, 0xFFFFFF, false);
            graphics.drawString(font, "§8" + trim(job.getString("description"), 76), x + 8, y + 12, 0x999999, false);
            y += 36;
        }
        graphics.drawString(font, "§8工作前走到对应建筑 24 格内；建筑工/矿工/伐木工会自己走路与取料。",
                x, top + panelHeight - 42, 0x888888, false);
    }

    private void renderMarket(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = left + 10;
        int y = top + 64;
        graphics.drawString(font, "§6市场 §7（商品来自市场木桶，价格随库存浮动）"
                + (snapshot.getBoolean("marketOpen") ? "" : " §c未完工"), x, y, 0xFFFFFF, false);
        y += 11;
        graphics.drawString(font, "§a你的货币 §f" + snapshot.getInt("playerCurrency") + " "
                + snapshot.getString("currencyName")
                + "   §8左键买/卖各 1 个，货币为真实物品", x, y, 0xFFFFFF, false);
        y += 15;
        ListTag market = snapshot.getList("market", 10);
        int perPage = 6;
        int pages = Math.max(1, (market.size() + perPage - 1) / perPage);
        marketPage = Math.max(0, Math.min(marketPage, pages - 1));
        int start = marketPage * perPage;
        int end = Math.min(market.size(), start + perPage);
        for (int i = start; i < end; i++) {
            CompoundTag good = market.getCompound(i);
            String item = good.getString("item");
            int row = i - start;
            int gx = x + (row % 2) * (panelWidth / 2);
            int gy = y + (row / 2) * 48 + 6;
            drawItemSlot(graphics, item, good.getInt("stock"), gx, gy, mouseX, mouseY);
            graphics.drawString(font, "§f" + trim(itemName(item), 12), gx + 22, gy + 1, 0xFFFFFF, false);
            graphics.drawString(font, "§e" + good.getInt("price") + " " + snapshot.getString("currencyName")
                    + " §8库存 " + good.getInt("stock"), gx + 22, gy + 11, 0xDDDDDD, false);
        }
        drawPlayerInventory(graphics, x, top + panelHeight - 66, mouseX, mouseY);
    }

    private void drawItemSlot(GuiGraphics graphics, String itemId, int count, int x, int y, int mouseX, int mouseY) {
        drawItemSlot(graphics, itemId, count, x, y, mouseX, mouseY, null);
    }

    private void drawItemSlot(GuiGraphics graphics, String itemId, int count, int x, int y,
                              int mouseX, int mouseY, Component tooltipOverride) {
        graphics.fill(x, y, x + 18, y + 18, 0x80000000);
        graphics.fill(x, y, x + 18, y + 1, 0x40FFFFFF);
        ItemStack stack = stack(itemId, count);
        if (!stack.isEmpty()) {
            graphics.renderItem(stack, x + 1, y + 1);
            if (count > 1) {
                String label = count > 9999 ? "9999+" : String.valueOf(count);
                graphics.drawString(font, label, x + 17 - font.width(label), y + 10, 0xFFFFFF, true);
            }
            Component tooltip = tooltipOverride == null
                    ? Component.literal(stack.getHoverName().getString() + " ×" + count)
                    : tooltipOverride;
            tooltips.add(new Tooltip(x, y, tooltip));
        }
    }

    private ItemStack stack(String itemId, int count) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        if (id == null) {
            return ItemStack.EMPTY;
        }
        Item item = BuiltInRegistries.ITEM.get(id);
        if (item == BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("minecraft", "air"))) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = new ItemStack(item);
        stack.setCount(Math.max(1, Math.min(64, count)));
        return stack;
    }

    private String itemName(String itemId) {
        ItemStack stack = stack(itemId, 1);
        if (!stack.isEmpty()) {
            return stack.getHoverName().getString();
        }
        int colon = itemId.indexOf(':');
        return colon >= 0 ? itemId.substring(colon + 1) : itemId;
    }

    private String trim(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
