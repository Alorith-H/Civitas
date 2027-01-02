package com.civitas.client;

import com.civitas.network.CivitasNetwork;
import com.civitas.town.TownDecrees;
import net.minecraft.client.gui.components.EditBox;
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
import java.util.UUID;

/** Town management surface. Every item is shown with its real in-game icon. */
public final class TownScreen extends Screen {
    private record Tooltip(int x, int y, Component text) {
    }

    private CompoundTag snapshot;
    private int tab;
    private int proposalPage;
    private int marketPage;
    private CompoundTag supplyReply;
    private int supplyPage;
    private int supplyAge;
    private int sitePage;
    private int siteScroll;
    private int citizenPage;
    private int ordersPage;
    private int rolePage;
    private int jobPage;
    private int homePage;
    private int planPage;
    private static final int HOUSING = 9;
    private static final int GATHERINGS = 10;
    private int gatheringPage;
    private static final int HOME_ROWS = 7;
    private static final int JOB_ROWS = 6;
    private boolean showingDecrees;
    private float scale = 1;
    private String marketNotice = "";
    private volatile String lastMarketRequestId = "";
    private static final int GOLD = 0xFFEDC27D;
    private static final int MINT = 0xFF82D9BE;
    private static final int TEXT = 0xFFE6EDE8;
    private static final int MUTED = 0xFFABC0BF;
    private int left;
    private int top;
    private int panelWidth;
    private int panelHeight;
    private final List<Tooltip> tooltips = new ArrayList<>();

    public TownScreen(CompoundTag snapshot) {
        super(Component.literal("Civitas"));
        this.snapshot = snapshot;
        if (snapshot.contains("openTab")) {
            int open = snapshot.getInt("openTab");
            if (open >= 0 && open <= 7) {
                this.tab = open;
            }
        }
    }

    public void update(CompoundTag snapshot) {
        if (tab == 5 && !snapshot.contains("openTab")) {
            var old = this.snapshot.getList("sites", 10);
            var sites = snapshot.getList("sites", 10);
            String selected = old.getCompound(sitePage).getString("siteId");
            for (int i = 0; !selected.isBlank() && i < sites.size(); i++) {
                if (selected.equals(sites.getCompound(i).getString("siteId"))) {
                    sitePage = i;
                    break;
                }
            }
        }
        if (!snapshot.contains("decrees") || !snapshot.getString("townId").equals(this.snapshot.getString("townId"))) {
            showingDecrees = false;
            if (tab == HOUSING || tab == GATHERINGS) tab = 0;
        }
        this.snapshot = snapshot;
        if (snapshot.contains("openTab")) {
            int open = snapshot.getInt("openTab");
            if (open >= 0 && open <= 7) {
                showingDecrees = false;
                this.tab = open;
                this.proposalPage = 0;
                this.marketPage = 0;
                siteScroll = sitePage = citizenPage = rolePage = jobPage = 0;
                this.ordersPage = 0;
            }
        }
        this.rebuildWidgets();
    }

    /** Opens the player-facing banknote preview from the real overview entry. */
    public void openBanknoteDetails() {
        if (minecraft != null) {
            minecraft.setScreen(new BanknoteDetailScreen(this, snapshot));
        }
    }

    private void setTab(int tab) {
        showingDecrees = false;
        this.tab = tab;
        gatheringPage = homePage = planPage = 0;
        supplyPage = 0;
        supplyReply = null;
        if (tab == 6) requestSupplies();
        this.proposalPage = 0;
        this.marketPage = 0;
        siteScroll = sitePage = citizenPage = rolePage = jobPage = 0;
        this.ordersPage = 0;
        this.rebuildWidgets();
    }

    @Override
    protected void init() {
        super.init();
        panelWidth = 448;
        panelHeight = 344;
        scale = Math.min(1F, Math.min((width - 8F) / panelWidth, (height - 8F) / panelHeight));
        left = Math.round((width / scale - panelWidth) / 2);
        top = Math.round((height / scale - panelHeight) / 2);

        int tabY = top + 24;
        String[] labels = {"总览", "提案", "市民", "工作", "市场", "工地", "补货", "订单", "权限"};
        int tabWidth = (panelWidth - 16) / labels.length;
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            addRenderableWidget(new Button(left + 9 + i * tabWidth, tabY, tabWidth - 2, 19,
                    Component.literal(labels[i]), b -> setTab(index), narration -> narration.get()) {
                @Override
                protected void renderWidget(GuiGraphics g, int mx, int my, float delta) {
                    int x = getX(), y = getY();
                    boolean selected = tab == index;
                    g.fill(x, y, x + getWidth(), y + 19,
                            selected ? 0xFF32675F : isHoveredOrFocused() ? 0xFF38505A : 0xFF24343B);
                    if (selected) g.fill(x, y + 17, x + getWidth(), y + 19, GOLD);
                    g.drawCenteredString(font, getMessage(), x + getWidth() / 2, y + 5, selected ? GOLD : TEXT);
                }
            });
        }
        addRenderableWidget(new PanelButton(Component.literal("关闭"), b -> onClose())
                .bounds(left + panelWidth - 46, top + 4, 37, 16));

        switch (tab) {
            case 0 -> initOverview();
            case GATHERINGS -> initGatherings();
            case HOUSING -> initHomes();
            case 1 -> initProposals();
            case 2 -> initCitizens();
            case 3 -> initJobs();
            case 4 -> initMarket();
            case 5 -> initSites();
            case 6 -> initSupplies();
            case 7 -> initOrders();
            case 8 -> initRoles();
            default -> {
            }
        }
    }

    private void initPlan() {
        var plan = snapshot.getCompound("homePlan");
        var rows = plan.getList("materials", 10);
        int pages = Math.max(1, (rows.size() + 7) / 8);
        planPage = Math.min(planPage, pages - 1);
        pager(planPage, pages, page -> planPage = page);
        addRenderableWidget(new PanelButton(Component.literal("返回住所"), b -> sendAction("refresh", "", ""))
                .bounds(left + 10, top + 316, 74, 18));
        addRenderableWidget(new PanelButton(Component.literal("刷新清单"), b -> sendAction("housing", "", "plan"))
                .bounds(left + 88, top + 316, 72, 18));
        addRenderableWidget(new PanelButton(Component.literal("交主手材料"), b -> {
            if (minecraft.player != null) sendAction("housing",
                    BuiltInRegistries.ITEM.getKey(minecraft.player.getMainHandItem().getItem()).toString(), "supply");
        }).bounds(left + 164, top + 316, 92, 18)).active = !plan.getBoolean("ready");
        if (snapshot.getBoolean("canManage")) {
            addRenderableWidget(new PanelButton(Component.literal("开始升级"), b -> sendAction("housing", "", "upgrade"))
                    .bounds(left + 350, top + 52, 84, 18)).active = plan.getBoolean("ready");
        }
    }

    private void renderPlan(GuiGraphics g) {
        var plan = snapshot.getCompound("homePlan");
        var rows = plan.getList("materials", 10);
        g.drawString(font, "住所升级  Lv." + (plan.getInt("level") + 1) + "   " + plan.getString("pos")
                + "    第 " + (planPage + 1) + " 页", left + 14, top + 57, GOLD, false);
        g.drawString(font, "材料", left + 14, top + 80, MUTED, false);
        g.drawString(font, "所需", left + 260, top + 80, MUTED, false);
        g.drawString(font, "还缺", left + 350, top + 80, MUTED, false);
        for (int i = planPage * 8; i < Math.min(rows.size(), (planPage + 1) * 8); i++) {
            var row = rows.getCompound(i);
            int y = top + 101 + i % 8 * 23;
            g.drawString(font, fit(itemName(row.getString("item")), 220), left + 14, y, TEXT, false);
            g.drawString(font, Integer.toString(row.getInt("required")), left + 260, y, TEXT, false);
            int missing = row.getInt("missing");
            g.drawString(font, Integer.toString(missing), left + 350, y, missing > 0 ? GOLD : MINT, false);
        }
        g.drawString(font, "交料与开工需在住所 32 格内，材料进入共享仓库。", left + 14, top + 278, MUTED, false);
        g.drawString(font, snapshot.getString("homeNotice"), left + 14, top + 295, GOLD, false);
    }

    private void initHomes() {
        if (snapshot.contains("homePlan")) {
            initPlan();
            return;
        }
        ListTag homes = snapshot.getList("homes", 10);
        int pages = Math.max(1, (homes.size() + HOME_ROWS - 1) / HOME_ROWS);
        homePage = Math.min(homePage, pages - 1);
        pager(homePage, pages, page -> homePage = page);
        addRenderableWidget(new PanelButton(Component.literal("返回总览"), b -> setTab(0))
                .bounds(left + 10, top + 316, 78, 18));
        addRenderableWidget(new PanelButton(Component.literal("刷新住所"), b -> sendAction("refresh", "", ""))
                .bounds(left + 94, top + 316, 78, 18));
        boolean housed = !snapshot.getString("homeId").isBlank();
        boolean auto = snapshot.getBoolean("autoHousing");
        if (housed) addRenderableWidget(new PanelButton(Component.literal("升级清单"), b -> {
            planPage = 0;
            sendAction("housing", "", "plan");
        }).bounds(left + 257, top + 53, 86, 18));
        addRenderableWidget(new PanelButton(Component.literal(housed ? "退住" : auto ? "暂停分配" : "自动分配"),
                b -> sendAction("housing", "", housed ? "leave" : auto ? "pause" : "auto"))
                .bounds(left + 350, top + 53, 84, 18));
        for (int i = homePage * HOME_ROWS; i < Math.min(homes.size(), (homePage + 1) * HOME_ROWS); i++) {
            var home = homes.getCompound(i);
            String id = home.getString("id");
            boolean here = id.equals(snapshot.getString("homeId"));
            if (snapshot.getBoolean("canManage") && !here) {
                addRenderableWidget(new PanelButton(Component.literal("清单"), b -> {
                    planPage = 0;
                    sendAction("housing", id, "plan");
                }).bounds(left + 296, top + 96 + (i % HOME_ROWS) * 27, 48, 18));
            }
            boolean full = home.getInt("used") >= home.getInt("beds") || home.getBoolean("upgrading");
            String label = home.getBoolean("upgrading") ? "升级中" : here ? "现住所" : full ? "已满" : housed ? "换住" : "入住";
            addRenderableWidget(new PanelButton(Component.literal(label), b -> sendAction("housing", id, "move"))
                    .bounds(left + 350, top + 96 + (i % HOME_ROWS) * 27, 84, 18)).active = !here && !full;
        }
    }

    private void renderHomes(GuiGraphics g) {
        if (snapshot.contains("homePlan")) {
            renderPlan(g);
            return;
        }
        var homes = snapshot.getList("homes", 10);
        g.drawString(font, fit("我的住所  " + snapshot.getString("playerHome") + "    自动分配 "
                + (snapshot.getBoolean("autoHousing") ? "开" : "关"), 235), left + 14, top + 58, GOLD, false);
        g.drawString(font, "住宅与等级", left + 14, top + 80, MUTED, false);
        g.drawString(font, "坐标", left + 137, top + 80, MUTED, false);
        g.drawString(font, "已住/床位", left + 244, top + 80, MUTED, false);
        if (homes.isEmpty()) g.drawString(font, "暂无运营住宅。", left + 14, top + 101, TEXT, false);
        for (int i = homePage * HOME_ROWS; i < Math.min(homes.size(), (homePage + 1) * HOME_ROWS); i++) {
            var home = homes.getCompound(i);
            int y = top + 101 + (i % HOME_ROWS) * 27;
            g.drawString(font, fit(home.getString("name"), 117), left + 14, y, TEXT, false);
            g.drawString(font, home.getString("pos"), left + 137, y, MUTED, false);
            g.drawString(font, home.getInt("used") + " / " + home.getInt("beds"), left + 247, y, MINT, false);
        }
        g.drawString(font, snapshot.contains("homeNotice") ? snapshot.getString("homeNotice")
                : "换住只调整床位，不改变产权。退住后暂停自动分配。", left + 14, top + 293, GOLD, false);
        g.drawString(font, "第 " + (homePage + 1) + " 页", left + 202, top + 321, TEXT, false);
    }

    private void initOverview() {
        int y = top + panelHeight - 48;
        int x = left + 10;
        boolean member = snapshot.getBoolean("member");
        boolean canManage = snapshot.getBoolean("canManage");
        if (snapshot.getBoolean("canAssign")) {
            addRenderableWidget(new PanelButton(
                            Component.literal(isOn(TownDecrees.AUTO) ? "自动审批：开" : "自动审批：关"),
                            b -> toggleDecree(TownDecrees.AUTO))
                    .bounds(x, y, 80, 18));
            x += 83;
        }
        if (!member) {
            addRenderableWidget(new PanelButton(Component.literal("登记为市民"), b -> sendAction("join", "", ""))
                    .bounds(x, y, 70, 18));
            x += 73;
        }
        addRenderableWidget(new PanelButton(Component.literal("领取口粮"), b -> sendAction("eat", "", ""))
                .bounds(x, y, 70, 18));
        x += 73;
        addRenderableWidget(new PanelButton(Component.literal("存入食物"), b -> sendAction("deposit_food", "", ""))
                .bounds(x, y, 70, 18));

        if (member) {
            addRenderableWidget(new PanelButton(Component.literal("我的住所"), b -> setTab(HOUSING))
                    .bounds(left + 240, y, 70, 18));
        }
        int y2 = y + 22;
        addRenderableWidget(new PanelButton(Component.literal("工作一次"), b -> sendAction("work", "", ""))
                .bounds(left + 10, y2, 70, 18));
        addRenderableWidget(new PanelButton(Component.literal("旅馆+10"), b -> sendAction("innrate", "",
                        String.valueOf(snapshot.getInt("innNightlyRate") + 10)))
                .bounds(left + 315, y, 58, 18)).active = canManage;
        addRenderableWidget(new PanelButton(Component.literal("旅馆-10"), b -> sendAction("innrate", "",
                        String.valueOf(Math.max(1, snapshot.getInt("innNightlyRate") - 10))))
                .bounds(left + 378, y, 58, 18)).active = canManage;
        addRenderableWidget(new PanelButton(Component.literal("升级最近建筑"), b -> sendAction("upgrade", "", ""))
                .bounds(left + 85, y2, 84, 18)).active = canManage;
        addRenderableWidget(new PanelButton(Component.literal("重铺道路"), b -> sendAction("roads", "", ""))
                .bounds(left + 174, y2, 64, 18)).active = canManage;
        addRenderableWidget(new PanelButton(Component.literal("刷新"), b -> sendAction("refresh", "", ""))
                .bounds(left + 243, y2, 48, 18));
        addRenderableWidget(new PanelButton(Component.literal("指南"), b -> {
            if (minecraft != null && minecraft.player != null) {
                minecraft.player.displayClientMessage(Component.literal(
                        "§e真实经济：买地入金库、旅馆可调价、合住与多风格住宅。高等级宅会带动邻居向往升级。"), false);
            }
        }).bounds(left + 296, y2, 40, 18));
        addRenderableWidget(new PanelButton(Component.literal("金库纸币"), b -> openBanknoteDetails())
                .bounds(left + 344, y2, 72, 18));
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
            addRenderableWidget(new PanelButton(Component.literal("§a批准"), b -> sendAction("approve", id, ""))
                    .bounds(left + panelWidth - 152, buttonY, 64, 18)).active = canManage;
            addRenderableWidget(new PanelButton(Component.literal("§c驳回"), b -> sendAction("reject", id, ""))
                    .bounds(left + panelWidth - 82, buttonY, 64, 18)).active = canManage;
            y += 94;
        }
        if (pages > 1) {
            int pageY = top + panelHeight - 28;
            addRenderableWidget(new PanelButton(Component.literal("上一页"), b -> {
                proposalPage = Math.max(0, proposalPage - 1);
                rebuildWidgets();
            }).bounds(left + 10, pageY, 60, 18)).active = proposalPage > 0;
            addRenderableWidget(new PanelButton(Component.literal("下一页"), b -> {
                proposalPage = Math.min(pages - 1, proposalPage + 1);
                rebuildWidgets();
            }).bounds(left + 76, pageY, 60, 18)).active = proposalPage < pages - 1;
        }
    }

    private static final int ROLE_ROWS = 8;

    private boolean isOn(String name) {
        return "on".equals(snapshot.getCompound("decrees").getString(name));
    }

    private void toggleDecree(String name) {
        sendAction("decree", name, isOn(name) ? "off" : "on");
    }

    private void initDecrees() {
        addRenderableWidget(new PanelButton(Component.literal("返回权限"), b -> {
            showingDecrees = false;
            rebuildWidgets();
        }).bounds(left + 10, top + 316, 82, 18));
        addRenderableWidget(new PanelButton(Component.literal("刷新法令"), b -> sendAction("refresh", "", ""))
                .bounds(left + 98, top + 316, 82, 18));
        if (!snapshot.getBoolean("canAssign")) return;
        int row = 0;
        for (String name : TownDecrees.names()) {
            int y = top + 80 + row++ * 27;
            String label = TownDecrees.displayName(name);
            if (TownDecrees.TAX.equals(name) || TownDecrees.isBudget(name)) {
                EditBox input = addRenderableWidget(new EditBox(font, left + 173, y, 96, 18, Component.literal(label)));
                input.setMaxLength(16);
                input.setHint(Component.literal(TownDecrees.isBudget(name) ? "非负整数" : "0–25"));
                addRenderableWidget(new PanelButton(Component.literal("设置" + label),
                        b -> sendAction("decree", name, input.getValue())).bounds(left + 276, y, 76, 18));
                if (TownDecrees.isBudget(name)) {
                    addRenderableWidget(new PanelButton(Component.literal("不限"),
                            b -> sendAction("decree", name, "off")).bounds(left + 358, y, 68, 18));
                }
            } else {
                addRenderableWidget(new PanelButton(Component.literal((isOn(name) ? "关闭" : "开启") + label),
                        b -> toggleDecree(name)).bounds(left + 173, y, 96, 18));
            }
        }
    }

    private void renderDecrees(GuiGraphics g) {
        boolean mayor = snapshot.getBoolean("canAssign");
        g.drawString(font, "城镇法令   " + (mayor ? "镇长可修改" : "只读，仅镇长可修改"), left + 18, top + 55, GOLD, false);
        int row = 0;
        for (String name : TownDecrees.names()) {
            int y = top + 85 + row++ * 27;
            String value = snapshot.getCompound("decrees").getString(name);
            if (TownDecrees.TAX.equals(name)) value += "%";
            else if (TownDecrees.isBudget(name)) value = "off".equals(value) ? "不限" : value;
            else value = isOn(name) ? "开" : "关";
            g.drawString(font, TownDecrees.displayName(name), left + 18, y, TEXT, false);
            g.drawString(font, value, left + 88, y, MINT, false);
        }
        g.drawString(font, "预算为剩余额度，0 表示停支，不限表示取消上限。", left + 18, top + 298, MUTED, false);
        g.drawString(font, snapshot.getString("decreeNotice"), left + 192, top + 321, GOLD, false);
    }

    private void initRoles() {
        if (showingDecrees) {
            initDecrees();
            return;
        }
        if (!snapshot.getBoolean("member")) return;
        ListTag members = snapshot.getList("members", 10);
        int pages = Math.max(1, (members.size() + ROLE_ROWS - 1) / ROLE_ROWS);
        rolePage = Math.min(rolePage, pages - 1);
        pager(rolePage, pages, page -> rolePage = page);
        addRenderableWidget(new PanelButton(Component.literal("刷新权限"), b -> sendAction("refresh", "", ""))
                .bounds(left + 10, top + panelHeight - 28, 82, 18));
        addRenderableWidget(new PanelButton(Component.literal("城镇法令"), b -> {
            showingDecrees = true;
            rebuildWidgets();
        }).bounds(left + 98, top + 316, 82, 18));
        if (!snapshot.getBoolean("canAssign")) return;
        for (int row = 0; row < ROLE_ROWS && rolePage * ROLE_ROWS + row < members.size(); row++) {
            CompoundTag member = members.getCompound(rolePage * ROLE_ROWS + row);
            if (!member.contains("playerId")) continue;
            boolean officer = member.getBoolean("officer");
            addRenderableWidget(new PanelButton(Component.literal(officer ? "罢免官员" : "任命官员"),
                    b -> sendAction(officer ? "officer_remove" : "officer_add",
                            member.getString("playerId"), snapshot.getString("townId")))
                    .bounds(left + 350, top + 99 + row * 26, 80, 18));
        }
    }

    private void renderRoles(GuiGraphics g) {
        if (showingDecrees) {
            renderDecrees(g);
            return;
        }
        int x = left + 16;
        g.drawString(font, "镇长可任免官员、调整税率与法令。官员可审批提案。", x, top + 69, TEXT, false);
        if (!snapshot.getBoolean("member")) {
            g.drawString(font, "玩家名册仅成员可见", x, top + 101, MUTED, false);
            return;
        }
        ListTag members = snapshot.getList("members", 10);
        g.drawString(font, "玩家成员    第 " + (rolePage + 1) + " 页    共 " + members.size() + " 人",
                x, top + 85, MINT, false);
        for (int row = 0; row < ROLE_ROWS && rolePage * ROLE_ROWS + row < members.size(); row++) {
            CompoundTag member = members.getCompound(rolePage * ROLE_ROWS + row);
            int y = top + 104 + row * 26;
            g.drawString(font, fit(member.getString("name"), 176), x, y, TEXT, false);
            g.drawString(font, member.getString("role"), x + 182, y, GOLD, false);
            g.drawString(font, fit(member.getString("job"), 90), x + 236, y, MUTED, false);
        }
    }

    private void initCitizens() {
        if (!snapshot.getBoolean("member")) return;
        int pages = Math.max(1, (snapshot.getList("citizens", 10).size() + 5) / 6);
        citizenPage = Math.min(citizenPage, pages - 1);
        pager(citizenPage, pages, page -> citizenPage = page);
        addRenderableWidget(new PanelButton(Component.literal("城镇集会"), b -> {
            setTab(GATHERINGS);
            sendAction("gathering", "", "");
        }).bounds(left + 98, top + panelHeight - 28, 74, 18));
        addRenderableWidget(new PanelButton(Component.literal("刷新状态"), b -> sendAction("refresh", "", ""))
                .bounds(left + 10, top + panelHeight - 28, 82, 18));
    }

    private void initGatherings() {
        var rows = snapshot.getList("gatherings", 10);
        int pages = Math.max(1, (rows.size() + 6) / 7);
        gatheringPage = Math.min(gatheringPage, pages - 1);
        pager(gatheringPage, pages, page -> gatheringPage = page);
        for (int i = 0; i < 7 && gatheringPage * 7 + i < rows.size(); i++) {
            var row = rows.getCompound(gatheringPage * 7 + i);
            addRenderableWidget(new PanelButton(Component.literal("参加集会"),
                    b -> sendAction("gathering", row.getString("id"), "join"))
                    .bounds(left + 359, top + 92 + i * 30, 75, 18)).active = row.getBoolean("ready");
        }
        addRenderableWidget(new PanelButton(Component.literal("返回名册"), b -> setTab(2))
                .bounds(left + 10, top + 316, 75, 18));
        addRenderableWidget(new PanelButton(Component.literal("刷新集会"), b -> sendAction("gathering", "", ""))
                .bounds(left + 92, top + 316, 75, 18));
    }

    private void renderGatherings(GuiGraphics g) {
        var rows = snapshot.getList("gatherings", 10);
        String status = snapshot.contains("gatherStatus") ? snapshot.getString("gatherStatus") : "请刷新集会";
        g.drawString(font, "城镇集会    " + status, left + 13, top + 69, GOLD, false);
        if (rows.isEmpty() && snapshot.contains("gatherings"))
            g.drawString(font, "暂无运营中的公共场所", left + 13, top + 97, MUTED, false);
        for (int i = 0; i < 7 && gatheringPage * 7 + i < rows.size(); i++) {
            var row = rows.getCompound(gatheringPage * 7 + i);
            int y = top + 97 + i * 30;
            g.drawString(font, fit(row.getString("name"), 86), left + 13, y, GOLD, false);
            g.drawString(font, fit(row.getString("pos"), 133), left + 102, y, 0xFFFFFF, false);
            g.drawString(font, "空闲 " + row.getInt("guests") + "   " + row.getString("state"), left + 240, y, MUTED, false);
        }
        g.drawCenteredString(font, (gatheringPage + 1) + " / " + Math.max(1, (rows.size() + 6) / 7), left + 235, top + 321, MUTED);
    }

    private void initJobs() {
        ListTag jobs = snapshot.getList("jobs", 10);
        boolean member = snapshot.getBoolean("member");
        int pages = Math.max(1, (jobs.size() + JOB_ROWS - 1) / JOB_ROWS);
        jobPage = Math.min(jobPage, pages - 1);
        pager(jobPage, pages, page -> jobPage = page);
        addRenderableWidget(new PanelButton(Component.literal("刷新岗位"), b -> sendAction("refresh", "", ""))
                .bounds(left + 10, top + 316, 78, 18));
        String currentJob = snapshot.getString("playerJobId");
        if (member && !currentJob.isBlank()) {
            addRenderableWidget(new PanelButton(Component.literal("辞去本职"),
                    b -> sendAction("leave_job", currentJob, "")).bounds(left + 362, top + 52, 74, 18));
        }
        int y = top + 82;
        for (int i = jobPage * JOB_ROWS; i < Math.min((jobPage + 1) * JOB_ROWS, jobs.size()); i++) {
            CompoundTag job = jobs.getCompound(i);
            String id = job.getString("id");
            boolean current = snapshot.getString("playerJobId").equals(id);
            addRenderableWidget(new PanelButton(Component.literal(current ? "工作一次" : "接取"),
                    b -> sendAction(current ? "work" : "job", "", id))
                    .bounds(left + 368, y, 68, 18)).active = member && job.getInt("slots") > 0;
            if (job.getBoolean("canHelp")) {
                String label = job.getString("action").equals("FARM") ? "帮农一次" : "帮运一次";
                addRenderableWidget(new PanelButton(Component.literal(label), b -> sendAction("help_job", id, ""))
                        .bounds(left + 292, y, 72, 18));
            }
            y += 36;
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (tab == 6 && ++supplyAge >= 40) requestSupplies();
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

    private void pager(int page, int pages, java.util.function.IntConsumer change) {
        if (pages <= 1) return;
        int x = left + panelWidth - 134, y = top + panelHeight - 28;
        addRenderableWidget(new PanelButton(Component.literal("上一页"), button -> {
            change.accept(page - 1);
            rebuildWidgets();
        }).bounds(x, y, 60, 18)).active = page > 0;
        addRenderableWidget(new PanelButton(Component.literal("下一页"), button -> {
            change.accept(page + 1);
            rebuildWidgets();
        }).bounds(x + 64, y, 60, 18)).active = page + 1 < pages;
    }

    private void requestSupplies() {
        supplyAge = 0;
        sendAction("supply_report", snapshot.getString("townId"), "");
    }

    public void updateSupplies(CompoundTag reply) {
        if (tab != 6 || !snapshot.getString("townId").equals(reply.getString("townId"))) return;
        supplyReply = reply;
        rebuildWidgets();
    }

    public boolean isMarketTab() {
        return tab == 4;
    }

    public boolean isOrdersTab() {
        return tab == 7;
    }

    public void setMarketNotice(String notice) {
        this.marketNotice = notice == null ? "" : notice;
    }

    public String marketNotice() {
        return marketNotice;
    }

    public String lastMarketRequestId() {
        return lastMarketRequestId;
    }

    private ListTag supplyGroups() {
        return supplyReply == null ? new ListTag() : supplyReply.getList("supplies", 10);
    }

    // One material per page, with a single shared total even when several sites compete.
    private static final int SITES_PER_PAGE = 8;

    private int supplyPages() {
        int pages = 0;
        for (var entry : supplyGroups()) {
            int count = ((CompoundTag) entry).getList("sites", 10).size();
            pages += Math.ceilDiv(count, SITES_PER_PAGE);
        }
        return Math.max(1, pages);
    }

    private void initSupplies() {
        int pages = supplyPages();
        supplyPage = Math.min(supplyPage, pages - 1);
        pager(supplyPage, pages, page -> supplyPage = page);
        addRenderableWidget(new PanelButton(Component.literal("刷新补货"), b -> requestSupplies())
                .bounds(left + 10, top + 316, 82, 18));
    }

    private void renderSupplies(GuiGraphics g, int mx, int my) {
        int x = left + 14;
        g.drawString(font, "共享调拨  /  仅统计各工地当前一步，每 2 秒更新", x, top + 69, MUTED, false);
        if (supplyGroups().isEmpty()) {
            String status = supplyReply == null ? "正在查询仓库…" : !supplyReply.contains("supplies")
                    ? "仅限镇长在本镇所在维度查看" : "当前没有待送的共享调拨请求";
            g.drawCenteredString(font, status, left + 224, top + 166, GOLD);
            return;
        }
        int page = supplyPage;
        for (var entry : supplyGroups()) {
            CompoundTag group = (CompoundTag) entry;
            ListTag sites = group.getList("sites", 10);
            int pages = Math.ceilDiv(sites.size(), SITES_PER_PAGE);
            if (page >= pages) {
                page -= pages;
                continue;
            }
            String item = group.getString("item");
            int missing = group.getInt("missing");
            g.fill(x - 4, top + 84, left + 438, top + 130, 0xFF20353B);
            drawItemSlot(g, item, sites.size(), x, top + 87, mx, my);
            g.drawString(font, fit(itemLabel(item), 156) + " ×" + sites.size(), x + 24, top + 92, TEXT, false);
            g.drawString(font, "仓存 " + group.getInt("stock") + "    在途 " + group.getInt("transit")
                    + "    合计缺 " + missing, x + 214, top + 92, missing > 0 ? GOLD : MINT, false);
            String hint = missing == 0 ? "现有库存和在途物资足够，无需补货"
                    : group.contains("box") ? "请补 " + missing + " 件到仓箱  (" + group.getString("box") + ")"
                    : "暂未确认可达仓箱，请稍后刷新或直接补到对应工地箱";
            g.drawString(font, hint, x, top + 113, missing > 0 ? GOLD : MINT, false);
            int start = page * SITES_PER_PAGE;
            for (int i = start; i < Math.min(sites.size(), start + SITES_PER_PAGE); i++) {
                var row = sites.getCompound(i);
                int y = top + 141 + 21 * (i - start);
                boolean carried = row.getBoolean("carried");
                g.drawString(font, fit(row.getString("location"), 316), x, y, TEXT, false);
                g.drawString(font, carried ? "×1   在途" : "×1   待送", x + 338, y, carried ? MINT : GOLD, false);
            }
            g.drawCenteredString(font, "材料清单  " + (supplyPage + 1) + " / " + supplyPages(), left + 215, top + 321, MUTED);
            return;
        }
    }

    private void supplySite(CompoundTag site, boolean batch) {
        if (minecraft.player == null) return;
        CompoundTag request = new CompoundTag();
        request.putString("action", "site_supply");
        request.putString("townId", snapshot.getString("townId"));
        request.putString("target", site.getString("siteId"));
        request.putLong("box", site.getLong("supplyBox"));
        request.putBoolean("batch", batch);
        request.putString("arg", BuiltInRegistries.ITEM.getKey(minecraft.player.getMainHandItem().getItem()).toString());
        CivitasNetwork.sendAction(request);
    }

    private void initSites() {
        int pages = Math.max(1, snapshot.getList("sites", 10).size());
        sitePage = Math.min(sitePage, pages - 1);
        pager(sitePage, pages, page -> { sitePage = page; siteScroll = 0; });
        var site = snapshot.getList("sites", 10).getCompound(sitePage);
        if (site.contains("supplyBox")) {
            addRenderableWidget(new PanelButton(Component.literal("交主手"), b -> supplySite(site, false))
                    .bounds(left + 98, top + 316, 64, 18));
            addRenderableWidget(new PanelButton(Component.literal("同类补齐"), b -> supplySite(site, true))
                    .bounds(left + 166, top + 316, 76, 18));
        }
        addRenderableWidget(new PanelButton(Component.literal("刷新工地"), b -> sendAction("refresh", "", ""))
                .bounds(left + 10, top + panelHeight - 28, 82, 18));
    }

    private void renderSites(GuiGraphics g) {
        ListTag sites = snapshot.getList("sites", 10);
        int x = left + 10, y = top + 68;
        if (sites.isEmpty()) {
            g.drawCenteredString(font, "暂无在建工地", left + panelWidth / 2, top + 146, GOLD);
            g.drawCenteredString(font, "通过提案后，可在这里查看施工进度与材料缺口。", left + panelWidth / 2, top + 165, MUTED);
            return;
        }
        CompoundTag site = sites.getCompound(sitePage);
        if (site.contains("supplyBox")) {
            String hint = "箱 " + site.getString("boxPos") + "  六格内可交料，同类补齐会取背包内相同材料。";
            if (site.getString("siteId").equals(snapshot.getString("supplySite"))) hint = snapshot.getString("supplyNotice");
            g.drawString(font, fit(hint, 420), left + 14, top + 51, GOLD, false);
        } else if (site.contains("cutterBox")) {
            g.drawString(font, fit("补料箱 " + site.getString("cutterBox")
                    + "  " + site.getString("cutterNotice"), 420), left + 14, top + 51, GOLD, false);
        }
        int percent = Math.clamp(site.getInt("progress"), 0, 100);
        g.fill(x, y, x + 428, y + 64, 0xFF22383D);
        g.fill(x, y, x + 3, y + 64, GOLD);
        g.drawString(font, fit(site.getString("name") + "   Lv." + site.getInt("level")
                + "   " + site.getString("status"), 345), x + 10, y + 7, GOLD, false);
        g.drawString(font, percent + "%", x + 390, y + 7, MINT, false);
        g.fill(x + 10, y + 22, x + 418, y + 27, 0xFF0E1B21);
        g.fill(x + 10, y + 22, x + 10 + 408 * percent / 100, y + 27, MINT);
        ListTag phases = site.getList("phases", 10);
        if (phases.size() == 5) {
            String[] names = {"地基", "墙体", "屋顶", "内装", "装饰"};
            boolean current = true;
            for (int i = 0; i < names.length; i++) {
                CompoundTag phase = phases.getCompound(i);
                int remaining = phase.getInt("left");
                int color = remaining == 0 ? MINT : current ? GOLD : MUTED;
                int sx = x + 10 + i * 82;
                g.fill(sx, y + 31, sx + 79, y + 45, 0xFF14282F);
                g.drawString(font, names[i] + " " + (remaining == 0 ? "完成" : "余" + remaining),
                        sx + 4, y + 34, color, false);
                if (phase.getInt("delayed") > 0) g.fill(sx + 74, y + 34, sx + 77, y + 41, 0xFFFFA086);
                if (remaining > 0) current = false;
            }
        } else g.drawString(font, fit(site.getString("phase"), 403), x + 10, y + 34, TEXT, false);
        g.drawString(font, fit("所有人  " + site.getString("owner"), 195), x + 10, y + 50, MUTED, false);
        String counts = "工地箱 " + site.getInt("stores") + "    已建 " + site.getInt("placed") + "/" + site.getInt("total");
        g.drawString(font, counts, x + 416 - font.width(counts), y + 50, TEXT, false);
        y += 71;
        g.fill(x, y, x + 210, y + 165, 0xFF1E3037);
        g.fill(x + 216, y, x + 428, y + 165, 0xFF1E3037);
        boolean ramp = site.getInt("stairs") > 0;
        if (ramp) {
            int sy = y + 108;
            g.fill(x + 5, sy, x + 205, sy + 52, 0xFF13262B);
            String issue = site.getString("issue");
            g.drawString(font, "施工楼梯  " + site.getInt("laid") + "/" + site.getInt("stairs"),
                    x + 10, sy + 6, GOLD, false);
            String state = issue.isEmpty() ? site.getString("access") : issue;
            g.drawString(font, state, x + 199 - font.width(state), sy + 6, issue.isEmpty() ? MINT : 0xFFFFA086, false);
            g.fill(x + 10, sy + 19, x + 199, sy + 22, 0xFF29434B);
            g.fill(x + 10, sy + 19, x + 10 + 189 * site.getInt("laid") / site.getInt("stairs"), sy + 22, MINT);
            g.drawString(font, fit("入口  " + site.getString("entry"), 189), x + 10, sy + 26, TEXT, false);
            g.drawString(font, "工地箱橡木板  " + site.getInt("boards"), x + 10, sy + 39, MUTED, false);
        }
        ListTag workers = site.getList("workers", 10);
        g.drawString(font, "施工人员   " + workers.size(), x + 8, y + 8, GOLD, false);
        if (workers.isEmpty()) g.drawString(font, "暂无人认领施工任务", x + 8, y + 31, MUTED, false);
        for (int i = 0; i < Math.min(ramp ? 3 : 5, workers.size()); i++) {
            CompoundTag person = workers.getCompound(i);
            int row = y + 27 + i * 27;
            g.drawString(font, fit(person.getString("name") + "   " + person.getString("job"), 194), x + 8, row, TEXT, false);
            g.drawString(font, fit(person.getString("activity"), 194), x + 8, row + 11, MUTED, false);
        }
        ListTag mats = site.getList("materials", 10);
        g.drawString(font, "材料缺口", x + 224, y + 8, GOLD, false);
        g.drawString(font, "库存 / 余需", x + 356, y + 8, MUTED, false);
        int rows = 0;
        int shortage = 0;
        for (int i = 0; i < mats.size(); i++) if (mats.getCompound(i).getInt("lack") > 0) shortage++;
        siteScroll = Math.clamp(siteScroll, 0, Math.max(0, shortage - 8));
        for (int i = 0; i < mats.size(); i++) {
            CompoundTag mat = mats.getCompound(i);
            if (mat.getInt("lack") <= 0) continue;
            if (++rows <= siteScroll || rows > siteScroll + 8) continue;
            int row = y + 12 + (rows - siteScroll) * 15;
            g.drawString(font, fit(itemLabel(mat.getString("item")), 93), x + 224, row, TEXT, false);
            g.drawString(font, "-" + mat.getInt("lack"), x + 319, row, 0xFFFFA086, false);
            g.drawString(font, mat.getInt("have") + " / " + mat.getInt("need"), x + 359, row, MUTED, false);
        }
        if (rows == 0) g.drawString(font, mats.isEmpty() ? "暂无待用材料" : "剩余材料已备齐", x + 224, y + 31, MINT, false);
        if (rows > 8) g.drawString(font, "滚轮查看  " + (siteScroll + 1) + "–" + (siteScroll + 8) + " / " + rows, x + 224, y + 149, MUTED, false);
        g.drawCenteredString(font, (sitePage + 1) + " / " + sites.size(), left + 277, top + 321, MUTED);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (tab == 5 && x / scale >= left + 226 && x / scale < left + 438
                && y / scale >= top + 139 && y / scale < top + 304 && vertical != 0) {
            siteScroll = Math.max(0, siteScroll - (int) Math.signum(vertical));
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    private void initMarket() {
        ListTag market = snapshot.getList("market", 10);
        int perPage = 6;
        int pages = Math.max(1, (market.size() + perPage - 1) / perPage);
        marketPage = Math.max(0, Math.min(marketPage, pages - 1));
        int start = marketPage * perPage;
        int end = Math.min(market.size(), start + perPage);
        int rowsTop = top + 98;
        boolean marketOpen = snapshot.getBoolean("marketOpen");
        for (int i = start; i < end; i++) {
            CompoundTag good = market.getCompound(i);
            String item = good.getString("item");
            int row = i - start;
            int x = left + 10 + (row % 2) * (panelWidth / 2);
            int y = rowsTop + (row / 2) * 46;
            int stock = good.getInt("stock");
            int price = good.getInt("price");
            addRenderableWidget(new PanelButton(Component.literal("买"), b -> {
                String requestId = UUID.randomUUID().toString();
                lastMarketRequestId = requestId;
                sendAction("market_buy", "", item + "|" + stock + "|" + price + "|" + requestId);
            })
                    .bounds(x + 96, y + 4, 30, 18)).active = marketOpen;
            addRenderableWidget(new PanelButton(Component.literal("卖"), b -> {
                String requestId = UUID.randomUUID().toString();
                lastMarketRequestId = requestId;
                sendAction("market_sell", "", item + "|" + stock + "|" + price + "|" + requestId);
            })
                    .bounds(x + 128, y + 4, 30, 18)).active = marketOpen;
            addRenderableWidget(new PanelButton(Component.literal("订"), b -> {
                String requestId = UUID.randomUUID().toString();
                lastMarketRequestId = requestId;
                int deliveryFee = good.getInt("deliveryFee");
                int total = good.getInt("deliveryTotal");
                sendAction("market_order", "", item + "|" + stock + "|" + price + "|"
                        + requestId + "|" + snapshot.getInt("deliveryX") + "|"
                        + snapshot.getInt("deliveryY") + "|" + snapshot.getInt("deliveryZ")
                        + "|" + deliveryFee + "|" + total);
            }).bounds(x + 160, y + 4, 30, 18)).active = marketOpen;
        }
        if (pages > 1) {
            int pageY = top + panelHeight - 30;
            addRenderableWidget(new PanelButton(Component.literal("上一页"), b -> {
                marketPage = Math.max(0, marketPage - 1);
                rebuildWidgets();
            }).bounds(left + 10, pageY, 60, 18)).active = marketPage > 0;
            addRenderableWidget(new PanelButton(Component.literal("下一页"), b -> {
                marketPage = Math.min(pages - 1, marketPage + 1);
                rebuildWidgets();
            }).bounds(left + 76, pageY, 60, 18)).active = marketPage < pages - 1;
        }
    }

    private void initOrders() {
        if (!snapshot.getBoolean("member")) return;
        ListTag orders = snapshot.getList("marketOrders", 10);
        int perPage = 6;
        int pages = Math.max(1, (orders.size() + perPage - 1) / perPage);
        ordersPage = Math.max(0, Math.min(ordersPage, pages - 1));
        int start = ordersPage * perPage;
        int end = Math.min(orders.size(), start + perPage);
        for (int i = start; i < end; i++) {
            CompoundTag order = orders.getCompound(i);
            if (!order.getBoolean("cancellable")) continue;
            String id = order.getString("id");
            String label = "RETURNED".equals(order.getString("status")) ? "退款" : "取消";
            int row = i - start;
            int y = top + 82 + row * 36;
            addRenderableWidget(new PanelButton(Component.literal(label), b -> {
                lastMarketRequestId = id;
                sendAction("market_order_cancel", "", id);
            }).bounds(left + panelWidth - 74, y + 3, 56, 18));
        }
        if (pages > 1) {
            pager(ordersPage, pages, page -> ordersPage = page);
        }
    }

    private void sendAction(String action, String target, String arg) {
        CompoundTag tag = new CompoundTag();
        if ("housing".equals(action)) {
            tag.putString("townId", snapshot.getString("townId"));
            tag.putString("from", snapshot.getString("homeId"));
            var plan = snapshot.getCompound("homePlan");
            tag.putInt("level", plan.getInt("level"));
            tag.putString("home", plan.contains("id") ? plan.getString("id")
                    : "plan".equals(arg) && !target.isBlank() ? target : snapshot.getString("homeId"));
        }
        if ("gathering".equals(action) || "decree".equals(action) || "help_job".equals(action) || "leave_job".equals(action)) {
            tag.putString("townId", snapshot.getString("townId"));
        }
        tag.putString("action", action);
        tag.putString("target", target == null ? "" : target);
        tag.putString("arg", arg == null ? "" : arg);
        CivitasNetwork.sendAction(tag);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (showingDecrees && (getFocused() instanceof EditBox || keyCode < GLFW.GLFW_KEY_1 || keyCode > GLFW.GLFW_KEY_9)) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_9) {
            setTab(keyCode - GLFW.GLFW_KEY_1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_T && snapshot.getBoolean("canAssign")) {
            toggleDecree(TownDecrees.AUTO);
            return true;
        }
        if (snapshot.getBoolean("canManage") && (keyCode == GLFW.GLFW_KEY_A || keyCode == GLFW.GLFW_KEY_R)
                && !snapshot.getList("proposals", 10).isEmpty()) {
            ListTag proposals = snapshot.getList("proposals", 10);
            String id = proposals.getCompound(tab == 1 ? proposalPage * 2 : 0).getUUID("id").toString();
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
        int screenX = mouseX, screenY = mouseY;
        mouseX = (int) (mouseX / scale);
        mouseY = (int) (mouseY / scale);
        graphics.pose().pushPose();
        graphics.pose().scale(scale, scale, 1);
        tooltips.clear();
        super.render(graphics, mouseX, mouseY, partialTick);
        drawBase(graphics);
        switch (tab) {
            case 0 -> renderOverview(graphics, mouseX, mouseY);
            case GATHERINGS -> renderGatherings(graphics);
            case HOUSING -> renderHomes(graphics);
            case 1 -> renderProposals(graphics, mouseX, mouseY);
            case 2 -> renderCitizens(graphics, mouseX, mouseY);
            case 3 -> renderJobs(graphics);
            case 4 -> renderMarket(graphics, mouseX, mouseY);
            case 5 -> renderSites(graphics);
            case 6 -> renderSupplies(graphics, mouseX, mouseY);
            case 7 -> renderOrders(graphics, mouseX, mouseY);
            case 8 -> renderRoles(graphics);
            default -> {
            }
        }
        graphics.pose().popPose();
        for (Tooltip tooltip : tooltips) {
            if (mouseX >= tooltip.x() && mouseX < tooltip.x() + 18
                    && mouseY >= tooltip.y() && mouseY < tooltip.y() + 18) {
                graphics.renderTooltip(font, tooltip.text(), screenX, screenY);
            }
        }
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int r = left + panelWidth, b = top + panelHeight;
        graphics.fill(0, 0, (int) (width / scale) + 1, (int) (height / scale) + 1, 0x93060F14);
        graphics.fill(left + 3, top + 4, r + 3, b + 4, 0xA0070E12);
        graphics.fill(left, top, r, b, 0xFFA78150);
        graphics.fill(left + 1, top + 1, r - 1, b - 1, 0xFF14242B);
        graphics.fill(left + 2, top + 2, r - 2, top + 22, 0xFF263E42);
        graphics.fill(left + 9, top + 46, r - 9, top + 61, 0xFF20353B);
        graphics.fill(left + 9, b - (tab == 0 ? 53 : 33), r - 9, b - (tab == 0 ? 52 : 32), 0xFF43555A);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        return super.mouseClicked(x / scale, y / scale, button);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return super.mouseReleased(x / scale, y / scale, button);
    }

    private String fit(String text, int pixels) {
        return font.width(text) <= pixels ? text : font.plainSubstrByWidth(text, pixels - font.width("…")) + "…";
    }

    private void drawBase(GuiGraphics graphics) {
        String name = snapshot.getString("townName");
        graphics.drawString(font, "§6CIVITAS  §f/  " + fit(name, 300), left + 10, top + 7, 0xFFFFFF, true);
        // These panels use the summary line for their own heading or deposit feedback.
        if (tab == HOUSING || tab == 3 || showingDecrees
                || tab == 5 && (snapshot.getList("sites", 10).getCompound(sitePage).contains("supplyBox")
                || snapshot.getList("sites", 10).getCompound(sitePage).contains("cutterBox"))) return;
        int avgSat = snapshot.getInt("averageSatisfaction");
        String avgTone = avgSat >= 70 ? "§a" : (avgSat >= 40 ? "§e" : "§c");
        graphics.drawString(font, "角色 " + snapshot.getString("role")
                        + "   人口 " + snapshot.getInt("population")
                        + "   成员 " + snapshot.getInt("memberCount")
                        + "   " + avgTone + "满意度 " + avgSat + "/100",
                left + 14, top + 49, 0xFFD9D9D9, false);
    }

    private void renderOverview(GuiGraphics g, int mx, int my) {
        int x = left + 10, y = top + 66;
        String[] labels = {"入住床位", "即食储备", "仓库物品", "城镇金库"};
        String[] values = {snapshot.getInt("bedsUsed") + " / " + snapshot.getInt("housingCapacity"),
                "" + snapshot.getInt("food"), "" + snapshot.getInt("stockTotal"),
                snapshot.getBoolean("member") ? snapshot.getInt("treasuryYuan") + " 元" : "仅成员可见"};
        for (int i = 0; i < 4; i++) {
            int cx = x + 108 * i;
            g.fill(cx, y, cx + 104, y + 33, 0xFF233A40);
            g.drawString(font, labels[i], cx + 7, y + 5, MUTED, false);
            g.drawString(font, values[i], cx + 7, y + 18, i == 3 ? GOLD : MINT, false);
        }
        y += 38;
        String center = snapshot.getInt("centerX") + ", " + snapshot.getInt("centerY") + ", " + snapshot.getInt("centerZ");
        g.drawString(font, fit("规划   " + snapshot.getString("planner"), 236), x + 3, y, TEXT, false);
        g.drawString(font, "中心   " + center + "    半径 " + snapshot.getInt("radius"), x + 246, y, MUTED, false);
        y += 15;
        g.fill(x, y, x + 238, y + 117, 0xFF1F3239);
        g.fill(x + 243, y, x + 428, y + 117, 0xFF1F3239);
        ListTag buildings = snapshot.getList("buildings", 10);
        g.drawString(font, "建筑   " + buildings.size(), x + 7, y + 6, GOLD, false);
        g.drawString(font, "等级       状态          岗位    库存", x + 74, y + 6, MUTED, false);
        for (int i = 0; i < Math.min(6, buildings.size()); i++) {
            CompoundTag row = buildings.getCompound(i);
            int by = y + 22 + i * 14;
            if (i % 2 == 0) g.fill(x + 4, by - 2, x + 234, by + 10, 0xFF192C32);
            g.drawString(font, fit(row.getString("type"), 63), x + 7, by, TEXT, false);
            g.drawString(font, row.getInt("level") + "/" + row.getInt("maxLevel"), x + 74, by, GOLD, false);
            String status = row.getString("status");
            boolean work = status.contains("建设") || status.contains("升级");
            g.drawString(font, fit(status + (work ? " " + row.getInt("progress") + "%" : ""), 63),
                    x + 109, by, work ? GOLD : MINT, false);
            g.drawString(font, "" + row.getInt("jobs"), x + 176, by, TEXT, false);
            g.drawString(font, "" + row.getInt("stored"), x + 205, by, TEXT, false);
        }
        if (buildings.size() > 6) g.drawString(font, "另有 " + (buildings.size() - 6) + " 座建筑", x + 7, y + 105, MUTED, false);
        int ix = x + 250;
        grid(g, "仓库  ·  " + snapshot.getInt("warehouseBarrels") + " 个木桶", "stock", ix, y + 6, mx, my);
        grid(g, "随身背包", "playerInventory", ix, y + 62, mx, my);
        y += 122;
        g.fill(x, y, x + 428, y + 45, 0xFF20343A);
        g.drawString(font, fit("职业  " + snapshot.getString("playerJob") + "     住所  " + snapshot.getString("playerHome")
                + "     个人贡献  " + snapshot.getLong("playerContribution"), 302), x + 7, y + 8, TEXT, false);
        g.drawString(font, fit("余额  " + snapshot.getInt("playerCurrency") + " " + snapshot.getString("currencyName"), 109),
                x + 313, y + 8, MINT, false);
        g.drawString(font, snapshot.getBoolean("member") ? "已发工资  " + snapshot.getLong("wagesPaid") + " 元"
                : "已发工资  仅成员可见", x + 7, y + 26, MUTED, false);
        g.drawString(font, "旅馆  " + snapshot.getInt("innNightlyRate") + " 元 / 晚", x + 313, y + 26, GOLD, false);
    }

    private void grid(GuiGraphics g, String title, String key, int x, int y, int mx, int my) {
        g.drawString(font, title, x, y, GOLD, false);
        ListTag list = snapshot.getList(key, 10);
        for (int i = 0; i < 18; i++) {
            int cx = x + i % 9 * 19, cy = y + 12 + i / 9 * 19;
            if (i < list.size()) {
                CompoundTag item = list.getCompound(i);
                drawItemSlot(g, item.getString("item"), item.getInt("count"), cx, cy, mx, my);
            } else {
                g.fill(cx, cy, cx + 18, cy + 18, 0xFF14262C);
            }
        }
    }

    private void drawPlayerInventory(GuiGraphics graphics, int x, int y, int mouseX, int mouseY) {
        graphics.drawString(font, "§7玩家背包", x, y, 0x999999, false);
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
        if (snapshot.getBoolean("member")) renderGrowth(graphics, x, top + 254);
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
            graphics.drawString(font, "§7" + fit(proposal.getString("reason"), 413), x + 4, y + 12, 0xBBBBBB, false);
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
            graphics.drawString(font, fit(materialStatus, 409), x + 4, y + 49, 0xFFFFFF, false);
            String caption = "§7提案 " + (i + 1) + "/" + proposals.size()
                    + (snapshot.getBoolean("canManage") ? "" : "（无审批权限）");
            if (proposal.contains("landPrice")) {
                String buyer = proposal.getBoolean("landVaultFull") ? "§c金库已满"
                        : proposal.getBoolean("landBuyer") ? "§a购地市民支付至金库" : "§c暂无市民付得起";
                caption = "§6宅地 " + proposal.getInt("landArea") + " 格 · 地价 " + proposal.getInt("landPrice") + " 元  " + buyer;
            }
            graphics.drawString(font, fit(caption, panelWidth - 174), x + 4, y + 66, 0x777777, false);
            y += 94;
        }
        if (pages > 1) {
            graphics.drawString(font, "§7第 " + (proposalPage + 1) + "/" + pages + " 页", left + 150,
                    top + panelHeight - 24, 0xAAAAAA, false);
        }
    }

    private void renderGrowth(GuiGraphics g, int x, int y) {
        g.fill(x, y, x + 428, y + 53, 0xFF20343A);
        String era = com.civitas.city.Era.parse(snapshot.getString("cityEra")).display();
        String next = snapshot.getString("nextEra");
        String progress = next.isEmpty() ? era + "   已达到最高城镇等级"
                : era + " → " + next + "   人口 " + snapshot.getInt("population") + "/"
                + snapshot.getInt("eraPopulation") + "   金库 " + snapshot.getInt("treasuryYuan")
                + "/" + snapshot.getInt("eraTreasury") + " 元";
        g.drawString(font, fit(progress, 414), x + 7, y + 6, GOLD, false);
        String migration = "迁入条件   空床 " + snapshot.getInt("migrationBeds") + "/1"
                + "   食物 " + snapshot.getInt("food") + "/" + snapshot.getInt("migrationFood")
                + "   满意度 " + snapshot.getInt("averageSatisfaction") + "/" + snapshot.getInt("migrationMood");
        g.drawString(font, fit(migration, 414), x + 7, y + 21, TEXT, false);
        int grant = snapshot.getInt("pendingGrant");
        String detail = !snapshot.getBoolean("hallReady") && grant > 0
                ? "首座市政厅完工后一次性拨款 " + grant + " 元，并开始规划。"
                : !snapshot.getBoolean("hallReady") ? "市政厅完工后开始规划，并检查城镇晋级条件。"
                : !snapshot.getBoolean("migrationEnabled") ? "迁入已关闭，镇长可在权限页修改城镇法令。"
                : snapshot.getBoolean("migrationFull") ? "已达到迁入人口上限。"
                : snapshot.getBoolean("migrationToday") ? "今日已有新市民迁入，明日再检查。"
                : snapshot.getInt("food") < snapshot.getInt("migrationFood")
                ? "还缺 " + (snapshot.getInt("migrationFood") - snapshot.getInt("food"))
                    + " 份即食口粮。可存入面包或苹果，小麦需先烘焙。"
                : "每日最多迁入一人。空床已扣除玩家和现有市民所需床位。";
        g.drawString(font, fit(detail, 414), x + 7, y + 36, MUTED, false);
    }

    private void renderCitizens(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = left + 10;
        int y = top + 64;
        if (!snapshot.getBoolean("member")) {
            graphics.drawString(font, "§7加入城镇后才能查看市民名册。", x, y, MUTED, false);
            return;
        }
        graphics.drawString(font, "§6市民名册 §7（饥饿/精力/满意/存款，第二行是随身物品栏）", x, y, 0xFFFFFF, false);
        y += 13;
        ListTag citizens = snapshot.getList("citizens", 10);
        if (citizens.isEmpty()) {
            graphics.drawString(font, "§7暂无 NPC 市民。确保住宅有空床并等待迁入。", x, y, 0xAAAAAA, false);
            return;
        }
        for (int i = citizenPage * 6; i < Math.min(citizens.size(), citizenPage * 6 + 6); i++) {
            CompoundTag citizen = citizens.getCompound(i);
            int sat = citizen.getInt("satisfaction");
            String satTone = sat >= 70 ? "§a" : (sat >= 40 ? "§e" : "§c");
            graphics.drawString(font, "§f" + citizen.getString("name") + "  §a" + citizen.getString("job")
                    + "  §7饥饿 " + citizen.getInt("hunger")
                    + " 精力 " + citizen.getInt("energy")
                    + " " + satTone + "满意 " + sat
                    + " §7存款 " + citizen.getInt("savings")
                    + "  §7" + fit(citizen.getString("activity"), 118), x, y, 0xFFFFFF, false);
            ListTag inventory = citizen.getList("inventory", 10);
            for (int n = 0; n < inventory.size() && n < 9; n++) {
                CompoundTag item = inventory.getCompound(n);
                drawItemSlot(graphics, item.getString("item"), item.getInt("count"),
                        x + 2 + n * 18, y + 11, mouseX, mouseY);
            }
            String held = citizen.getString("held");
            if (!held.isBlank()) {
                graphics.drawString(font, "§7手持", x + 2 + 9 * 18 + 4, y + 14, 0x999999, false);
                drawItemSlot(graphics, held, 1, x + 2 + 9 * 18 + 26, y + 11, mouseX, mouseY);
            }
            y += 32;
        }
        int memberY = top + panelHeight - 70;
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
        graphics.drawString(font, fit("职业与岗位    本职  " + snapshot.getString("playerJob"), 334), x, top + 57, GOLD, false);
        y += 15;
        ListTag jobs = snapshot.getList("jobs", 10);
        if (jobs.isEmpty()) {
            graphics.drawString(font, "§7没有职业数据。检查 data/civitas/jobs/*.json。", x, y, 0xAAAAAA, false);
            return;
        }
        for (int i = jobPage * JOB_ROWS; i < Math.min(jobs.size(), (jobPage + 1) * JOB_ROWS); i++) {
            CompoundTag job = jobs.getCompound(i);
            String id = job.getString("id");
            boolean current = snapshot.getString("playerJobId").equals(id);
            graphics.drawString(font, "§f" + job.getString("name") + " §7[" + job.getString("action") + "]"
                    + "  在岗 " + job.getInt("workers") + "/" + job.getInt("slots")
                    + (current ? "  §a← 当前" : ""), x, y, 0xFFFFFF, false);
            graphics.drawString(font, "§7" + fit(job.getString("description"), 266), x + 8, y + 12, 0x999999, false);
            y += 36;
        }
        graphics.drawString(font, "第 " + (jobPage + 1) + " 页    我的贡献 " + snapshot.getLong("playerContribution"),
                left + 102, top + 321, GOLD, false);
        graphics.drawString(font, "§7农民或搬运工缺人时可帮工一次，保留本职。接取会更换职业。",
                x, top + panelHeight - 42, 0x888888, false);
    }

    private void renderMarket(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = left + 10;
        int y = top + 64;
        graphics.drawString(font, "§6市场 §7（真实库存与货款；订=配送到当前位置）"
                + (snapshot.getBoolean("marketOpen") ? "" : " §c未完工"), x, y, 0xFFFFFF, false);
        y += 11;
        graphics.drawString(font, "§a你的货币 §f" + snapshot.getInt("playerCurrency") + " "
                + snapshot.getString("currencyName")
                + "   §7左键买/卖/订各 1 个，货币为真实物品", x, y, 0xFFFFFF, false);
        y += 11;
        if (snapshot.getBoolean("deliveryInRange")) {
            graphics.drawString(font, fit("§b配送至当前位置 " + MarketDeliveryText.format(snapshot.getDouble("deliveryDistance"))
                    + " 格：距离附加 " + snapshot.getInt("deliveryDistanceFee")
                    + " 元；基础费按商品 3% 向上取整（最低 1 元）", 426),
                    x, y, MINT, false);
        } else {
            graphics.drawString(font, fit("§c配送不可用：当前不在城镇配送范围内（市场 "
                    + snapshot.getInt("deliveryRange") + " 格内）", 426), x, y, 0xFFFF8080, false);
        }
        if (!marketNotice.isEmpty()) {
            graphics.drawString(font, fit(marketNotice, 420), x, top + panelHeight - 105, 0xFFEDC27D, false);
        }
        ListTag market = snapshot.getList("market", 10);
        int perPage = 6;
        int pages = Math.max(1, (market.size() + perPage - 1) / perPage);
        marketPage = Math.max(0, Math.min(marketPage, pages - 1));
        int start = marketPage * perPage;
        int end = Math.min(market.size(), start + perPage);
        int rowsTop = top + 98;
        for (int i = start; i < end; i++) {
            CompoundTag good = market.getCompound(i);
            String item = good.getString("item");
            int row = i - start;
            int gx = x + (row % 2) * (panelWidth / 2);
            int gy = rowsTop + (row / 2) * 46;
            drawItemSlot(graphics, item, good.getInt("stock"), gx, gy, mouseX, mouseY);
            graphics.drawString(font, "§f" + fit(itemName(item), 72), gx + 22, gy + 1, 0xFFFFFF, false);
            graphics.drawString(font, "§e" + good.getInt("price") + " "
                    + snapshot.getString("currencyName") + " §7库存 " + good.getInt("stock"),
                    gx + 22, gy + 11, 0xDDDDDD, false);
            if (!snapshot.getBoolean("deliveryInRange")) {
                graphics.drawString(font, "§c超出配送范围", gx + 22, gy + 21, 0xFFFF8080, false);
            } else {
                graphics.drawString(font, "§b订到手 " + good.getInt("deliveryTotal") + " 元§7(配送"
                        + good.getInt("deliveryFee") + ")", gx + 22, gy + 21, 0xCCE8FF, false);
            }
        }
        drawPlayerInventory(graphics, x, top + panelHeight - 88, mouseX, mouseY);
    }

    private void renderOrders(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = left + 14;
        int y = top + 64;
        if (!snapshot.getBoolean("member")) {
            graphics.drawString(font, "§7加入城镇后才能查看线上配送订单。", x, y, MUTED, false);
            return;
        }
        graphics.drawString(font, "§6线上市场订单 §7（真实商品/货款托管，搬运工配送到收货点）",
                x, y, 0xFFFFFF, false);
        graphics.drawString(font, "§7配送费 = 商品小计 3% 向上取整（最低 1）+ 首 32 格免费后每开始 32 格 1 元",
                x, y + 12, MUTED, false);
        ListTag orders = snapshot.getList("marketOrders", 10);
        if (orders.isEmpty()) {
            graphics.drawCenteredString(font, "暂无线上订单", left + panelWidth / 2, top + 160, MUTED);
            return;
        }
        int perPage = 6;
        int pages = Math.max(1, (orders.size() + perPage - 1) / perPage);
        ordersPage = Math.max(0, Math.min(ordersPage, pages - 1));
        int start = ordersPage * perPage;
        int end = Math.min(orders.size(), start + perPage);
        for (int i = start; i < end; i++) {
            CompoundTag order = orders.getCompound(i);
            int row = i - start;
            int rowY = top + 82 + row * 36;
            drawItemSlot(graphics, order.getString("item"), order.getInt("count"), x, rowY, mouseX, mouseY);
            String status = order.getString("statusLabel");
            int statusColor = switch (order.getString("status")) {
                case "DELIVERED" -> 0xFF8BE28B;
                case "CANCELLED" -> 0xFFB8C2CC;
                case "RETURNING", "RETURNED" -> 0xFFFFCC77;
                default -> 0xFFE6EDE8;
            };
            graphics.drawString(font, "§f" + status + " §7· " + fit(itemLabel(order.getString("item")), 120)
                    + " ×" + order.getInt("count"), x + 24, rowY, statusColor, false);
            String quote = "送到 (" + order.getInt("x") + "," + order.getInt("y") + "," + order.getInt("z")
                    + ") 距离 " + MarketDeliveryText.format(order.getDouble("distance"))
                    + " 格 · 商品 " + order.getInt("subtotal") + " + 配送 " + order.getInt("deliveryFee")
                    + "（基础 " + order.getInt("baseFee") + " / 距离 " + order.getInt("distanceFee")
                    + "）= " + order.getInt("total") + " 元";
            graphics.drawString(font, "§7" + fit(quote, 390), x + 24, rowY + 10, 0xCCD6D6, false);
            String reason = order.getString("reason");
            if (!reason.isBlank()) {
                graphics.drawString(font, "§8" + fit(reason, 340), x + 24, rowY + 20, 0x99AAAA, false);
            }
        }
    }

    /** Small indirection so the screen does not depend on the town package's formatting helper. */
    private static final class MarketDeliveryText {
        private static String format(double distance) {
            return String.format(java.util.Locale.ROOT, "%.1f", distance);
        }
    }

    private void drawItemSlot(GuiGraphics graphics, String itemId, int count, int x, int y, int mouseX, int mouseY) {
        drawItemSlot(graphics, itemId, count, x, y, mouseX, mouseY, null);
    }

    private void drawItemSlot(GuiGraphics graphics, String itemId, int count, int x, int y,
                              int mouseX, int mouseY, Component tooltipOverride) {
        graphics.fill(x, y, x + 18, y + 18, mouseX >= x && mouseX < x + 18 && mouseY >= y && mouseY < y + 18 ? 0xFF477369 : 0xFF0E191E);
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

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
