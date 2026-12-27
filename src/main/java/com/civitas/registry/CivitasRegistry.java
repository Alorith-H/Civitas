package com.civitas.registry;

import com.civitas.Civitas;
import com.civitas.block.BlueprintMarkerBlock;
import com.civitas.block.SiteFenceBlock;
import com.civitas.block.StationBlock;
import com.civitas.entity.CitizenEntity;
import com.civitas.entity.CitizenMenu;
import com.civitas.entity.SiteFenceEntity;
import com.civitas.item.CoinItem;
import com.civitas.item.NoteItem;
import com.civitas.item.TownCharterItem;
import com.civitas.item.TownLedgerItem;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class CivitasRegistry {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(Civitas.MODID);
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(Civitas.MODID);
    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(Registries.ENTITY_TYPE, Civitas.MODID);
    public static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, Civitas.MODID);
    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(Registries.MENU, Civitas.MODID);

    public static final DeferredBlock<SiteFenceBlock> SITE_FENCE = BLOCKS.register("site_fence",
            () -> new SiteFenceBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_YELLOW)
                    .strength(0.2F)
                    .sound(SoundType.WOOD)
                    .noCollission()
                    .noOcclusion()
                    .noLootTable()));

    public static final DeferredBlock<BlueprintMarkerBlock> BLUEPRINT_MARKER = BLOCKS.register("blueprint_marker",
            () -> new BlueprintMarkerBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN)
                    .strength(0.1F)
                    .sound(SoundType.GLASS)
                    .lightLevel(state -> 7)
                    .noCollission()
                    .noOcclusion()
                    .noLootTable()));

    public static final DeferredItem<TownCharterItem> TOWN_CHARTER = ITEMS.register("town_charter",
            () -> new TownCharterItem(new Item.Properties().stacksTo(1)));
    public static final DeferredHolder<Item, TownLedgerItem> TOWN_LEDGER = ITEMS.register("town_ledger",
            () -> new TownLedgerItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<CoinItem> COIN = ITEMS.register("coin",
            () -> new CoinItem(new Item.Properties().stacksTo(64)));
    public static final DeferredItem<NoteItem> NOTE_1 = note("note_1", 1);
    public static final DeferredItem<NoteItem> NOTE_5 = note("note_5", 5);
    public static final DeferredItem<NoteItem> NOTE_10 = note("note_10", 10);
    public static final DeferredItem<NoteItem> NOTE_20 = note("note_20", 20);
    public static final DeferredItem<NoteItem> NOTE_100 = note("note_100", 100);

    private static DeferredItem<NoteItem> note(String name, int yuan) {
        return ITEMS.register(name, () -> new NoteItem(yuan, new Item.Properties().stacksTo(64)));
    }
    public static final DeferredItem<net.minecraft.world.item.BlockItem> SITE_FENCE_ITEM =
            ITEMS.registerSimpleBlockItem("site_fence", SITE_FENCE, new Item.Properties());


    /** Building-specific workstations: {@code civitas:<kind>_station}. Kind to block, in creative-tab order. */
    public static final java.util.Map<String, DeferredBlock<StationBlock>> STATIONS = new java.util.LinkedHashMap<>();
    public static final java.util.Map<String, DeferredItem<net.minecraft.world.item.BlockItem>> STATION_ITEMS =
            new java.util.LinkedHashMap<>();

    /** Share the pure station IDs with offline phase checks without initializing the registries. */
    public static final class StationSpecs {
        private StationSpecs() {}

        private static final String[][] specs = {
            {"town_hall", "16"},
            {"house", "15"},
            {"house_double", "16"},
            {"house_family", "12"},
            {"house_birch", "13"},
            {"house_spruce", "16"},
            {"house_stone", "13"},
            {"inn", "16"},
            {"mine", "13"},
            {"warehouse", "16"},
            {"farm", "14"},
            {"lumber_camp", "16"},
            {"market", "16"},
            {"police", "16"},
            {"bakery", "16"},
            {"builder_hut", "12"},
            {"orchard", "15"},
            {"ranch", "12"},
            {"fishery", "16"},
            {"quarry", "15"},
            {"hunting_lodge", "14"},
            {"apiary", "16"},
            {"kitchen", "14"},
            {"brewery", "16"},
            {"smeltery", "15"},
            {"sawmill", "14"},
            {"weaving_house", "16"},
            {"tannery", "16"},
            {"mill", "16"},
            {"blacksmith", "14"},
            {"carpentry", "13"},
            {"stonemason", "16"},
            {"toolsmith", "14"},
            {"weaponsmith", "16"},
            {"armorer", "16"},
            {"shop", "15"},
            {"trading_post", "16"},
            {"tavern", "16"},
            {"well", "15"},
            {"bridge", "16"},
            {"plaza", "16"},
            {"monument", "16"},
            {"school", "16"},
            {"library", "15"},
            {"clinic", "14"},
            {"church", "13"},
            {"shrine", "16"},
            {"council_hall", "16"},
            {"archive", "16"},
            {"outpost", "16"},
            {"barracks", "16"},
            {"city_wall", "13"},
            {"city_gate", "15"},
            {"watchtower", "15"},
            {"waystation", "16"},
            {"dock", "13"},
            {"warehouse_branch", "14"}
        };
        public static final java.util.List<String> KINDS = java.util.Arrays.stream(specs)
                .map(spec -> spec[0]).toList();
    }

    static {
        for (String[] spec : StationSpecs.specs) {
            String kind = spec[0];
            int height = Integer.parseInt(spec[1]);
            DeferredBlock<StationBlock> block = BLOCKS.register(kind + "_station",
                    () -> new StationBlock(BlockBehaviour.Properties.of()
                            .mapColor(MapColor.WOOD)
                            .strength(1.5F, 3.0F)
                            .sound(SoundType.WOOD)
                            .noOcclusion()
                            .ignitedByLava(), kind, height));
            STATIONS.put(kind, block);
            STATION_ITEMS.put(kind, ITEMS.registerSimpleBlockItem(kind + "_station", block, new Item.Properties()));
        }
    }

    public static final DeferredHolder<EntityType<?>, EntityType<CitizenEntity>> CITIZEN =
            ENTITIES.register("citizen", () -> EntityType.Builder
                    .of(CitizenEntity::new, MobCategory.CREATURE)
                    .sized(0.6F, 1.95F)
                    .clientTrackingRange(10)
                    .updateInterval(3)
                    .build("civitas:citizen"));

    public static final DeferredHolder<EntityType<?>, EntityType<SiteFenceEntity>> SITE_FENCE_ENTITY =
            ENTITIES.register("site_fence_mark", () -> EntityType.Builder
                    .of(SiteFenceEntity::new, MobCategory.MISC)
                    .sized(0.9F, 1.0F)
                    .clientTrackingRange(96)
                    .updateInterval(20)
                    .build("civitas:site_fence_mark"));

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> TAB = TABS.register("civitas",
            () -> CreativeModeTab.builder(CreativeModeTab.Row.TOP, 0)
                    .title(Component.translatable("itemGroup.civitas"))
                    .icon(() -> new ItemStack(TOWN_CHARTER.get()))
                    .displayItems((parameters, output) -> {
                        output.accept(TOWN_CHARTER.get());
                        output.accept(TOWN_LEDGER.get());
                        output.accept(NOTE_1.get());
                        output.accept(NOTE_5.get());
                        output.accept(NOTE_10.get());
                        output.accept(NOTE_20.get());
                        output.accept(NOTE_100.get());
                        output.accept(SITE_FENCE_ITEM.get());
                        STATION_ITEMS.values().forEach(item -> output.accept(item.get()));
                    })
                    .build());

    private CivitasRegistry() {
    }

    public static final net.neoforged.neoforge.registries.DeferredHolder<MenuType<?>, MenuType<CitizenMenu>> CITIZEN_MENU =
            MENUS.register("citizen", () -> net.neoforged.neoforge.common.extensions.IMenuTypeExtension.create(
                    (windowId, inventory, data) -> CitizenMenu.fromNetwork(windowId, inventory, data)));

    public static void register(net.neoforged.bus.api.IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        ENTITIES.register(modBus);
        TABS.register(modBus);
        MENUS.register(modBus);
    }
}
