package com.civitas.city;

import java.util.List;

/**
 * Industrial and modern blueprints are not built yet. The era ids, the material
 * language and the building kinds are fixed here so a later pack can fill them
 * without changing how a town resolves {@code eras/<era>/<kind>}.
 */
public final class FutureEras {
    public record PlannedEra(Era era, String materials, List<String> kinds) {
    }

    private static final List<String> KINDS = List.of(
            "town_hall", "house", "house_family", "warehouse", "builder_hut",
            "farm", "mine", "lumber_camp", "inn", "market");

    private FutureEras() {
    }

    public static List<PlannedEra> planned() {
        return List.of(
                new PlannedEra(Era.INDUSTRIAL,
                        "红砖、铁、大窗、烟囱、平缓屋顶、多层",
                        KINDS),
                new PlannedEra(Era.MODERN,
                        "混凝土、玻璃、平顶、大体量",
                        KINDS));
    }
}
