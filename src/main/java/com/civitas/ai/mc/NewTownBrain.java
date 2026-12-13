package com.civitas.ai.mc;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.TaskStatus;
import com.civitas.ai.mc.need.McNeedLedger;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.ai.settle.Provenance;
import com.civitas.ai.settle.TransactionResult;
import com.civitas.ai.supply.OwnerRegistry;
import java.util.List;
import java.util.Map;

/**
 * One planning step for a NEW town. Citizens level the site, clear a blocked
 * cell, gather a batch of material, and place one block only after settlement
 * has moved that material.
 */
public final class NewTownBrain {
    public static final int GATHER_BATCH = 16;
    public static final int CRAFT_BATCH = 16;
    public static final int HANDOFF_BATCH = 32;
    public static final String DIRT = "minecraft:dirt";
    public static final String COBBLE = "minecraft:cobblestone";

    public record Pos(int x, int y, int z) {
    }

    public interface Body {
        String id();

        String job();

        int x();

        int y();

        int z();

        int count(String itemId);

        void give(String itemId, int count);

        boolean take(String itemId, int count);

        void moveTo(int x, int y, int z);

        void activity(String text);

        default int roomFor(String itemId) {
            return Math.max(0, 64 - count(itemId));
        }
    }

    public interface Site {
        String id();

        String itemId();

        int x();

        int y();

        int z();

        boolean alreadyBuilt();

        /** Advances the real site cursor. Returns false when the block could not be placed. */
        boolean complete();

        default boolean needsLeveling() {
            return false;
        }

        default boolean waitingOnPlayer() {
            return false;
        }

        default Pos clutter() {
            return null;
        }

        default String clutterDrop() {
            return null;
        }

        default boolean digClutter() {
            return false;
        }

        default Pos hole() {
            return null;
        }

        default boolean fillHole() {
            return false;
        }

        default boolean fillHole(String itemId) {
            return fillHole();
        }

        default boolean obstructed() {
            return false;
        }

        default boolean cellLocked() {
            return false;
        }

        default String obstructionDrop() {
            return null;
        }

        default boolean digObstruction() {
            return false;
        }
    }

    public interface Grove {
        Pos nearestWood(int x, int y, int z);

        boolean chopWood(Pos pos);

        Pos nearestRock(int x, int y, int z);

        boolean mineRock(Pos pos);
    }

    private NewTownBrain() {
    }

    public static void tick(boolean newTown, List<Body> people, List<Site> sites, Grove grove,
                            OwnerRegistry owners, McNeedLedger ledger, McSettleSession session,
                            String townKey) {
        if (!newTown || people == null || people.isEmpty() || owners == null || ledger == null) {
            return;
        }
        for (Body body : people) {
            claim(owners, body.id(), townKey);
        }
        Site site = firstOpen(sites);
        if (site == null) {
            for (Body body : people) {
                body.activity("待命");
            }
            return;
        }
        if (ledger.stack().isEmpty()) {
            ledger.stack().pushWork(site.id(), null, 0L, 1L, 1_000_000L,
                    TaskStatus.RUNNING, 0L, Map.of(site.itemId(), Math.max(1, GATHER_BATCH)));
        }
        Body builder = firstJob(people, "builder");
        if (builder == null) {
            builder = people.get(0);
        }
        if (site.needsLeveling()) {
            if (site.clutter() == null && site.hole() == null) {
                builder.activity(site.waitingOnPlayer() ? "礼让玩家" : "地面已平整");
            } else {
                levelGround(builder, site, grove, session);
            }
            for (Body body : people) {
                if (body != builder) {
                    body.activity("配合整地");
                }
            }
            working(ledger, people);
            return;
        }
        for (Body body : people) {
            craftPlanks(session, body, site.itemId());
        }
        if (site.alreadyBuilt() || site.obstructed() || builder.count(site.itemId()) > 0) {
            workSite(builder, site, session);
        }
        for (Body body : people) {
            if (body == builder && (site.obstructed() || builder.count(site.itemId()) > 0 || site.alreadyBuilt())) {
                continue;
            }
            if (body.count(site.itemId()) > 0
                    && (body.count(site.itemId()) >= HANDOFF_BATCH || !moreMaterial(grove, body, site.itemId()))) {
                if (body != builder) {
                    handOff(session, body, builder, site.itemId());
                }
                continue;
            }
            String raw = rawFor(site.itemId());
            if (body.count(raw) < GATHER_BATCH && body.roomFor(raw) > 0) {
                gather(body, grove, site.itemId());
            } else {
                body.activity("材料够一批");
            }
        }
        working(ledger, people);
    }

    private static void levelGround(Body body, Site site, Grove grove, McSettleSession session) {
        Pos clutter = site.clutter();
        if (clutter != null) {
            if (site.cellLocked()) {
                body.activity("礼让玩家");
                return;
            }
            if (distance(body, clutter.x(), clutter.y(), clutter.z()) > 2) {
                body.moveTo(clutter.x(), clutter.y(), clutter.z());
                body.activity("去整地");
                return;
            }
            String drop = site.clutterDrop();
            if (!site.digClutter()) {
                body.activity("这里挖不开");
                return;
            }
            keep(session, body, drop, "level");
            body.activity("清理地面");
            return;
        }
        Pos hole = site.hole();
        if (hole == null) {
            body.activity("地面已平整");
            return;
        }
        String fill = body.count(DIRT) > 0 ? DIRT : body.count(COBBLE) > 0 ? COBBLE : null;
        if (fill == null) {
            gather(body, grove, COBBLE);
            return;
        }
        if (distance(body, hole.x(), hole.y(), hole.z()) > 2) {
            body.moveTo(hole.x(), hole.y(), hole.z());
            body.activity("去填坑");
            return;
        }
        if (!settleTake(session, body, fill, 1, "fill-" + body.id()) || !body.take(fill, 1)) {
            body.activity("结算未扣料");
            return;
        }
        if (!site.fillHole(fill)) {
            body.give(fill, 1);
            settleGive(session, body, fill, 1, "fill-back");
            body.activity("坑填不上");
            return;
        }
        body.activity("填平地基");
    }

    private static void workSite(Body body, Site site, McSettleSession session) {
        if (site.obstructed()) {
            if (site.cellLocked()) {
                body.activity("这一格玩家占用");
                return;
            }
            if (distance(body, site.x(), site.y(), site.z()) > 2) {
                body.moveTo(site.x(), site.y(), site.z());
                body.activity("去清阻挡");
                return;
            }
            String drop = site.obstructionDrop();
            if (!site.digObstruction()) {
                body.activity("这一格放不下去");
                return;
            }
            keep(session, body, drop, "clear");
            body.activity("挖掉阻挡");
            return;
        }
        if (site.alreadyBuilt()) {
            site.complete();
            body.activity("核对已有方块");
            return;
        }
        if (distance(body, site.x(), site.y(), site.z()) > 2) {
            body.moveTo(site.x(), site.y(), site.z());
            body.activity("赶往工地");
            return;
        }
        if (body.count(site.itemId()) <= 0 || session == null) {
            body.activity("等待材料");
            return;
        }
        if (!settleTake(session, body, site.itemId(), 1, "build-" + site.id()) || !body.take(site.itemId(), 1)) {
            body.activity("结算未扣料");
            return;
        }
        if (!site.complete()) {
            body.give(site.itemId(), 1);
            settleGive(session, body, site.itemId(), 1, "build-back");
            body.activity("这一格放不下去");
            return;
        }
        body.activity("砌筑");
    }

    private static void gather(Body body, Grove grove, String item) {
        if (grove == null) {
            body.activity("寻找材料");
            return;
        }
        boolean rock = isRock(item);
        String got = rock ? COBBLE : logFor(item);
        int chops = 0;
        while (body.count(got) < GATHER_BATCH && body.roomFor(got) > 0) {
            Pos node = rock ? grove.nearestRock(body.x(), body.y(), body.z())
                    : grove.nearestWood(body.x(), body.y(), body.z());
            if (node == null) {
                break;
            }
            if (distance(body, node.x(), node.y(), node.z()) > 2) {
                if (chops == 0) {
                    body.moveTo(node.x(), node.y(), node.z());
                    body.activity(rock ? "去采石" : "去砍树");
                }
                break;
            }
            boolean broke = rock ? grove.mineRock(node) : grove.chopWood(node);
            if (!broke) {
                if (chops == 0) {
                    body.activity("采集点被占");
                }
                break;
            }
            body.give(got, 1);
            chops++;
        }
        if (chops > 0) {
            body.activity(rock ? "采到圆石" : "砍到原木");
            return;
        }
        if (body.count(got) <= 0) {
            body.activity(rock ? "附近没有石头" : "附近没有树");
        }
    }

    private static void handOff(McSettleSession session, Body from, Body to, String item) {
        if (distance(from, to.x(), to.y(), to.z()) > 2) {
            from.moveTo(to.x(), to.y(), to.z());
            from.activity("把材料交给工匠");
            to.activity("等材料");
            return;
        }
        int amount = Math.min(from.count(item), HANDOFF_BATCH);
        amount = Math.min(amount, to.roomFor(item));
        if (amount <= 0) {
            return;
        }
        if (!settleTake(session, from, item, amount, "hand-" + from.id()) || !from.take(item, amount)) {
            from.activity("结算未扣料");
            return;
        }
        if (!settleGive(session, to, item, amount, "hand-to-" + to.id())) {
            from.give(item, amount);
            settleGive(session, from, item, amount, "hand-back-" + from.id());
            from.activity("交接失败");
            return;
        }
        to.give(item, amount);
        from.activity("交出一批材料");
        to.activity("拿到一批材料");
    }

    private static int craftPlanks(McSettleSession session, Body body, String planks) {
        if (planks == null || !planks.endsWith("_planks")) {
            return 0;
        }
        String log = logFor(planks);
        int batches = Math.min(body.count(log), CRAFT_BATCH);
        batches = Math.min(batches, body.roomFor(planks) / 4);
        if (batches <= 0) {
            return 0;
        }
        if (!settleTake(session, body, log, batches, "craft-in-" + body.id()) || !body.take(log, batches)) {
            return 0;
        }
        int made = batches * 4;
        if (!settleGive(session, body, planks, made, "craft-out-" + body.id())) {
            body.give(log, batches);
            settleGive(session, body, log, batches, "craft-back-" + body.id());
            return 0;
        }
        body.give(planks, made);
        body.activity("合成木板");
        return batches;
    }

    private static void keep(McSettleSession session, Body body, String item, String source) {
        if (item == null || item.isBlank()) {
            return;
        }
        body.give(item, 1);
        settleGive(session, body, item, 1, source + "-" + body.id());
    }

    private static boolean settleTake(McSettleSession session, Body body, String item, int count, String source) {
        if (session == null || body == null || item == null || count <= 0 || body.count(item) < count) {
            return false;
        }
        ensureBackpack(session, body.id());
        try {
            int port = session.service().backpack(body.id()).quantity(item);
            int real = body.count(item);
            if (real > port && !settleGive(session, body, item, real - port, source + "-mirror")) {
                return false;
            }
            int before = session.service().backpack(body.id()).quantity(item);
            TransactionResult debit = session.debit(true, true, lease(body.id()),
                    source + "-" + System.nanoTime(), item, count);
            int after = session.service().backpack(body.id()).quantity(item);
            return debit.status() == TransactionResult.Status.COMMITTED && before - after >= count;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static boolean settleGive(McSettleSession session, Body body, String item, int count, String source) {
        if (session == null || body == null || item == null || item.isBlank() || count <= 0) {
            return false;
        }
        ensureBackpack(session, body.id());
        try {
            Provenance provenance = new Provenance(
                    source + "-" + System.nanoTime(),
                    Provenance.SourceKind.GATHER, "town-work-" + body.id(),
                    item, count, session.clock().now(), source);
            TransactionResult credit = session.credit(true, true, lease(body.id()), provenance,
                    source + "-op-" + System.nanoTime());
            return credit.status() == TransactionResult.Status.COMMITTED;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static void ensureBackpack(McSettleSession session, String id) {
        try {
            session.service().backpack(id);
        } catch (IllegalArgumentException missing) {
            session.bindBackpack(id, 576, Map.of());
            session.lease(lease(id));
        }
    }

    private static ClaimToken lease(String id) {
        return new ClaimToken("town-work-" + id, id, 1L, 0L, 1_000_000_000L, ControlMode.NEW);
    }

    private static void claim(OwnerRegistry owners, String citizenId, String townKey) {
        try {
            owners.acquireCitizen(citizenId, "new-town-" + townKey, ControlMode.NEW, 0L, "new town tick");
        } catch (RuntimeException ignored) {
            // Already leased to this town, or another system still holds them.
        }
    }

    private static void working(McNeedLedger ledger, List<Body> people) {
        for (Body body : people) {
            ledger.noteWorker(body.id());
        }
    }

    private static boolean moreMaterial(Grove grove, Body body, String item) {
        if (grove == null) {
            return false;
        }
        Pos node = isRock(item) ? grove.nearestRock(body.x(), body.y(), body.z())
                : grove.nearestWood(body.x(), body.y(), body.z());
        return node != null;
    }

    private static Site firstOpen(List<Site> sites) {
        if (sites == null) {
            return null;
        }
        for (Site site : sites) {
            if (site != null && site.itemId() != null && !site.itemId().isBlank()) {
                return site;
            }
        }
        return null;
    }

    private static Body firstJob(List<Body> people, String token) {
        if (token == null) {
            return null;
        }
        for (Body body : people) {
            String job = body.job() == null ? "" : body.job();
            if (job.contains(token)) {
                return body;
            }
        }
        return null;
    }

    private static boolean isRock(String item) {
        return item != null && (item.contains("cobble") || item.contains("stone") || item.contains("deepslate"));
    }

    private static String rawFor(String item) {
        return isRock(item) ? COBBLE : logFor(item);
    }

    static String logFor(String item) {
        if (item == null) {
            return "minecraft:oak_log";
        }
        if (item.endsWith("_planks")) {
            String wood = item.substring(0, item.length() - "_planks".length());
            if (wood.endsWith("crimson") || wood.endsWith("warped")) {
                return wood + "_stem";
            }
            return wood + "_log";
        }
        if (item.endsWith("_log") || item.endsWith("_stem")) {
            return item;
        }
        return "minecraft:oak_log";
    }

    private static int distance(Body body, int x, int y, int z) {
        return Math.max(Math.abs(body.x() - x), Math.max(Math.abs(body.y() - y), Math.abs(body.z() - z)));
    }
}
