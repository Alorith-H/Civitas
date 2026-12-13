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
 * One planning step for a NEW town. It assigns citizens, remembers the work
 * frame, walks them toward wood or the site, and places a block only after a
 * settlement debit commits.
 */
public final class NewTownBrain {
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
                    TaskStatus.RUNNING, 0L, Map.of(site.itemId(), 1));
        }
        String item = site.itemId();
        Body builder = firstJob(people, "builder");
        if (builder == null) {
            builder = people.get(0);
        }
        if (builder.count(item) > 0 || site.alreadyBuilt()) {
            workSite(builder, site, session);
            for (Body body : people) {
                if (body != builder) {
                    body.activity("配合施工");
                }
            }
            return;
        }
        for (Body body : people) {
            if (body.count(logFor(item)) > 0 && item.endsWith("_planks")) {
                craftPlanks(body, item);
            }
        }
        Body carrier = null;
        for (Body body : people) {
            if (body.count(item) > 0) {
                carrier = body;
                break;
            }
        }
        if (carrier != null) {
            if (carrier == builder) {
                workSite(builder, site, session);
            } else {
                handOff(carrier, builder, item);
            }
            return;
        }
        for (Body body : people) {
            gather(body, grove, item);
        }
    }

    private static void workSite(Body body, Site site, McSettleSession session) {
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
        if (!debit(session, body, site)) {
            body.activity("结算未扣料");
            return;
        }
        if (!body.take(site.itemId(), 1)) {
            body.activity("背包没有材料");
            return;
        }
        if (!site.complete()) {
            body.give(site.itemId(), 1);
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
        Pos node = rock ? grove.nearestRock(body.x(), body.y(), body.z())
                : grove.nearestWood(body.x(), body.y(), body.z());
        if (node == null) {
            body.activity(rock ? "附近没有石头" : "附近没有树");
            return;
        }
        if (distance(body, node.x(), node.y(), node.z()) > 2) {
            body.moveTo(node.x(), node.y(), node.z());
            body.activity(rock ? "去采石" : "去砍树");
            return;
        }
        boolean broke = rock ? grove.mineRock(node) : grove.chopWood(node);
        if (!broke) {
            body.activity("采集点被占");
            return;
        }
        if (rock) {
            body.give("minecraft:cobblestone", 1);
            body.activity("采到圆石");
            return;
        }
        body.give(logFor(item), 1);
        if (item.endsWith("_planks")) {
            craftPlanks(body, item);
            body.activity("合成木板");
            return;
        }
        body.activity("砍到原木");
    }

    private static void handOff(Body from, Body to, String item) {
        if (distance(from, to.x(), to.y(), to.z()) > 2) {
            from.moveTo(to.x(), to.y(), to.z());
            from.activity("把材料交给工匠");
            to.activity("等材料");
            return;
        }
        if (from.take(item, 1)) {
            to.give(item, 1);
            from.activity("交出材料");
            to.activity("拿到材料");
        }
    }

    private static void craftPlanks(Body body, String planks) {
        String log = logFor(planks);
        if (body.count(planks) > 0 || body.count(log) <= 0) {
            return;
        }
        if (body.take(log, 1)) {
            body.give(planks, 4);
        }
    }

    private static boolean debit(McSettleSession session, Body body, Site site) {
        ensureBackpack(session, body.id());
        int real = body.count(site.itemId());
        int port = session.service().backpack(body.id()).quantity(site.itemId());
        try {
            if (real > port) {
                int missing = real - port;
                Provenance provenance = new Provenance(
                        "carry-" + body.id() + "-" + site.id() + "-" + System.nanoTime(),
                        Provenance.SourceKind.GATHER, "town-work-" + body.id(),
                        site.itemId(), missing, session.clock().now(), "carried material");
                TransactionResult credit = session.credit(true, true, lease(body.id()), provenance,
                        "mirror-" + body.id() + "-" + site.itemId() + "-" + System.nanoTime());
                if (credit.status() != TransactionResult.Status.COMMITTED) {
                    return false;
                }
            }
            int before = session.service().backpack(body.id()).quantity(site.itemId());
            TransactionResult debit = session.debit(true, true, lease(body.id()),
                    "build-" + site.id() + "-" + site.x() + "-" + site.y() + "-" + site.z()
                            + "-" + System.nanoTime(),
                    site.itemId(), 1);
            int after = session.service().backpack(body.id()).quantity(site.itemId());
            return debit.status() == TransactionResult.Status.COMMITTED && after < before;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static void ensureBackpack(McSettleSession session, String id) {
        try {
            session.service().backpack(id);
        } catch (IllegalArgumentException missing) {
            session.bindBackpack(id, 27, Map.of());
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
