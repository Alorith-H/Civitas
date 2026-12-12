package com.civitas.client;

import com.mojang.blaze3d.platform.NativeImage;
import java.util.UUID;

public final class VisualRegression {
    public static void run() {
        for (boolean slim : new boolean[]{false, true}) {
            UUID id = new UUID(1, 2);
            try (var skin = CitizenSkins.paint(id, slim, "builder");
                 var farmer = CitizenSkins.paint(id, slim, "farmer")) {
                assert skin.getPixelRGBA(21, 36) != farmer.getPixelRGBA(21, 36);
                int arm = slim ? 3 : 4;
                cuboid(skin, 0, 0, 8, 8, 8);
                cuboid(skin, 16, 16, 8, 4, 12);
                cuboid(skin, 40, 16, arm, 4, 12);
                cuboid(skin, 32, 48, arm, 4, 12);
                cuboid(skin, 0, 16, 4, 4, 12);
                cuboid(skin, 16, 48, 4, 4, 12);
            }
        }
    }

    private static void cuboid(NativeImage image, int u, int v, int width, int depth, int height) {
        for (int y = 0; y < depth + height; y++) {
            int start = y < depth ? depth : 0;
            int end = y < depth ? depth + 2 * width : 2 * (width + depth);
            for (int x = start; x < end; x++) {
                assert (image.getPixelRGBA(u + x, v + y) >>> 24) == 255 : (u + x) + "," + (v + y);
            }
        }
    }
}
