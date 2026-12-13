package com.civitas.ai.mc;

import com.civitas.ai.core.ControlMode;
import com.civitas.ai.mc.build.McBuildLedger;
import com.civitas.ai.mc.need.McNeedLedger;
import com.civitas.ai.mc.settle.McSettleSession;
import com.civitas.ai.supply.OwnerRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A freshly founded town has empty chests. Switching it to NEW and ticking
 * must claim citizens, open the site on the activity stack, walk someone to a
 * tree, craft the missing planks, and place one block. No place or haul API
 * is called from this test.
 */
public final class NewTownRegression {
    private NewTownRegression() {
    }

    public static void run() {
        legacyTickLeavesTheTownAlone();
        newTickBuildsFromABareSite();
        McBuildLedger orders = new McBuildLedger();
        assert orders.noteSite("hall", "minecraft:oak_planks");
        assert orders.openOrders() == 1;
        assert !orders.noteSite("hall", "minecraft:oak_planks");
        System.out.println("new town tick regression passed");
    }

    private static void legacyTickLeavesTheTownAlone() {
        Fixture world = Fixture.founded();
        NewTownBrain.tick(false, world.people, List.of(world.site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert world.owners.holders().isEmpty() : "LEGACY tick claimed a citizen";
        assert world.ledger.stack().isEmpty() : "LEGACY tick pushed a frame";
        assert world.grove.standing : "LEGACY tick chopped the tree";
        assert !world.site.placed : "LEGACY tick placed a block";
        assert world.moves == 0 : "LEGACY tick walked a citizen";
    }

    private static void newTickBuildsFromABareSite() {
        Fixture world = Fixture.founded();
        for (int tick = 0; tick < 8 && !world.site.placed; tick++) {
            NewTownBrain.tick(true, world.people, List.of(world.site), world.grove,
                    world.owners, world.ledger, world.session, "dev");
        }
        assert world.owners.holders().size() == 3 : "owners=" + world.owners.holders().size();
        for (OwnerRegistry.Holder holder : world.owners.holders()) {
            assert holder.ownerSystem() == ControlMode.NEW;
            assert holder.taskId().equals("new-town-dev");
        }
        assert world.ledger.stack().depth() >= 1 : "activity stack stayed empty";
        assert world.ledger.stack().frames().get(0).taskId().equals(world.site.id());
        assert world.moves > 0 : "nobody walked";
        assert !world.grove.standing : "the nearby tree was never chopped";
        assert world.site.placed : "the site block was never placed";
        assert world.site.placements == 1 : "placements=" + world.site.placements;
        assert world.builder("lin").count("minecraft:oak_planks") == 0;
        assert world.builder("zhou").count("minecraft:oak_planks") == 3;
        assert world.session.service().backpack("lin").quantity("minecraft:oak_planks") == 0;
        int completes = world.site.placements;
        int moves = world.moves;
        NewTownBrain.tick(false, world.people, List.of(world.site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert world.site.placements == completes : "LEGACY tick placed another block";
        assert world.moves == moves : "LEGACY tick walked after the switch";
        assert "砌筑".equals(world.builder("lin").activity) : world.builder("lin").activity;
        NewTownBrain.tick(true, world.people, List.of(world.site), world.grove,
                world.owners, world.ledger, world.session, "dev");
        assert world.site.placements == 1 : "a second tick placed the same cell again";
        assert "核对已有方块".equals(world.builder("lin").activity);
    }

    private static final class Fixture {
        final List<NewTownBrain.Body> people = new ArrayList<>();
        final FakeSite site = new FakeSite();
        final FakeGrove grove = new FakeGrove();
        final OwnerRegistry owners = new OwnerRegistry();
        final McNeedLedger ledger = new McNeedLedger();
        final McSettleSession session = new McSettleSession();
        int moves;

        static Fixture founded() {
            Fixture world = new Fixture();
            world.people.add(world.body("lin", "builder", 0, 64, 0));
            world.people.add(world.body("su", "builder", 1, 64, 0));
            world.people.add(world.body("zhou", "hauler", 11, 64, 10));
            return world;
        }

        FakeBody builder(String id) {
            for (NewTownBrain.Body body : people) {
                if (body.id().equals(id)) {
                    return (FakeBody) body;
                }
            }
            throw new IllegalStateException(id);
        }

        FakeBody body(String id, String job, int x, int y, int z) {
            return new FakeBody(id, job, x, y, z);
        }

        final class FakeBody implements NewTownBrain.Body {
            final String id;
            final String job;
            int x;
            int y;
            int z;
            String activity = "旧状态";
            final Map<String, Integer> bag = new LinkedHashMap<>();

            FakeBody(String id, String job, int x, int y, int z) {
                this.id = id;
                this.job = job;
                this.x = x;
                this.y = y;
                this.z = z;
            }

            @Override
            public String id() {
                return id;
            }

            @Override
            public String job() {
                return job;
            }

            @Override
            public int x() {
                return x;
            }

            @Override
            public int y() {
                return y;
            }

            @Override
            public int z() {
                return z;
            }

            @Override
            public int count(String itemId) {
                return bag.getOrDefault(itemId, 0);
            }

            @Override
            public void give(String itemId, int count) {
                bag.merge(itemId, count, Integer::sum);
            }

            @Override
            public boolean take(String itemId, int count) {
                int have = count(itemId);
                if (have < count) {
                    return false;
                }
                int left = have - count;
                if (left == 0) {
                    bag.remove(itemId);
                } else {
                    bag.put(itemId, left);
                }
                return true;
            }

            @Override
            public void moveTo(int tx, int ty, int tz) {
                moves++;
                x = tx;
                y = ty;
                z = tz;
            }

            @Override
            public void activity(String text) {
                activity = text;
            }
        }
    }

    private static final class FakeSite implements NewTownBrain.Site {
        boolean placed;
        int placements;

        @Override
        public String id() {
            return "town-hall";
        }

        @Override
        public String itemId() {
            return "minecraft:oak_planks";
        }

        @Override
        public int x() {
            return 20;
        }

        @Override
        public int y() {
            return 64;
        }

        @Override
        public int z() {
            return 10;
        }

        @Override
        public boolean alreadyBuilt() {
            return placed;
        }

        @Override
        public boolean complete() {
            if (!placed) {
                placed = true;
                placements++;
            }
            return true;
        }
    }

    private static final class FakeGrove implements NewTownBrain.Grove {
        boolean standing = true;

        @Override
        public NewTownBrain.Pos nearestWood(int x, int y, int z) {
            return standing ? new NewTownBrain.Pos(12, 64, 10) : null;
        }

        @Override
        public boolean chopWood(NewTownBrain.Pos pos) {
            if (!standing || pos == null) {
                return false;
            }
            standing = false;
            return true;
        }

        @Override
        public NewTownBrain.Pos nearestRock(int x, int y, int z) {
            return null;
        }

        @Override
        public boolean mineRock(NewTownBrain.Pos pos) {
            return false;
        }
    }
}
