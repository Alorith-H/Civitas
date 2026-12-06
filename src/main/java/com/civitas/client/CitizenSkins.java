package com.civitas.client;

import com.civitas.entity.CitizenEntity;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Offline, original 64x64 player-skin generator. It never downloads a skin and
 * never uses a real player's texture. The UUID seeds skin tone, hair, clothes and
 * small details; the same UUID plus job therefore always produces the same skin.
 *
 * <p>NativeImage packed ints are ABGR on little-endian (setPixelRGBA naming is
 * historical). Writing 0xAARRGGBB made peach tones render as light blue.
 */
public final class CitizenSkins {
    private static final Map<String, ResourceLocation> CACHE = new HashMap<>();

    private static final int[] SKIN_TONES = {
            // Natural human complexions only (fair peach to deep brown).
            0xFFF3D2B5, 0xFFE6C09A, 0xFFD4A57A, 0xFFC08B5E, 0xFF9E6A42, 0xFF6F4A30
    };
    private static final int[] HAIR_COLORS = {
            0xFF17120F, 0xFF2B1D14, 0xFF4A2F1B, 0xFF6B4423, 0xFFA56A33, 0xFFD8B36A,
            0xFF8A2E1E, 0xFF6E6E6E
    };
    private static final int[] SHIRT_COLORS = {
            0xFF3C6E47, 0xFF475C7A, 0xFF8A4B3C, 0xFF6B5B8A, 0xFF8C7A3E, 0xFF2F6D6A
    };
    private static final int[] PANTS_COLORS = {
            0xFF2B3A55, 0xFF3B3B3B, 0xFF4A3A2A, 0xFF314A3A, 0xFF4A2B2B
    };

    private CitizenSkins() {
    }

    public static ResourceLocation texture(CitizenEntity entity) {
        boolean slim = entity.isSlim();
        String key = entity.getUUID() + "|" + (slim ? "slim" : "wide") + "|" + entity.jobId() + "|abgr2";
        return CACHE.computeIfAbsent(key, k -> create(entity.getUUID(), slim, entity.jobId()));
    }

    private static ResourceLocation create(UUID uuid, boolean slim, String jobId) {
        Random random = new Random(seed(uuid));
        int skin = rgba(SKIN_TONES[random.nextInt(SKIN_TONES.length)]);
        int skinShade = darken(skin, 0.82F);
        int hair = rgba(HAIR_COLORS[random.nextInt(HAIR_COLORS.length)]);
        int accent = rgba(jobAccent(jobId));
        int shirtBase = rgba(SHIRT_COLORS[random.nextInt(SHIRT_COLORS.length)]);
        int shirt = blend(shirtBase, accent, 0.55F);
        int pants = rgba(PANTS_COLORS[random.nextInt(PANTS_COLORS.length)]);
        int shoes = darken(pants, 0.55F);
        int eye = rgba(0xFF243447);
        int white = rgba(0xFFF5F5F5);

        NativeImage image = new NativeImage(64, 64, true);
        image.fillRect(0, 0, 64, 64, 0);

        // Head: hair cap, face, sides and back.
        image.fillRect(8, 8, 8, 8, skin);
        image.fillRect(9, 10, 6, 1, hair);       // fringe
        image.fillRect(8, 8, 8, 2, hair);
        image.fillRect(8, 0, 8, 8, hair);        // top
        image.fillRect(16, 0, 8, 8, skinShade);  // bottom
        image.fillRect(0, 8, 8, 8, hair);        // right
        image.fillRect(16, 8, 8, 8, hair);       // left
        image.fillRect(24, 8, 8, 8, hair);       // back
        image.fillRect(9, 11, 1, 1, eye);
        image.fillRect(13, 11, 1, 1, eye);
        image.fillRect(8, 11, 1, 1, white);
        image.fillRect(14, 11, 1, 1, white);
        image.fillRect(11, 14, 2, 1, darken(skin, 0.65F));
        if ((random.nextInt(4)) == 0) {
            image.fillRect(10, 13, 1, 1, skinShade);
            image.fillRect(13, 13, 1, 1, skinShade);
        }
        if ((random.nextInt(5)) == 0) {
            image.fillRect(8, 13, 5, 1, hair);
        }

        // Body front / back / sides.
        image.fillRect(20, 20, 8, 12, shirt);
        image.fillRect(32, 20, 8, 12, shirt);
        image.fillRect(16, 20, 4, 12, shirt);
        image.fillRect(28, 20, 4, 12, shirt);
        image.fillRect(20, 16, 8, 4, shirt);
        image.fillRect(28, 16, 8, 4, shirt);
        image.fillRect(20, 20, 8, 2, accent);     // collar
        image.fillRect(23, 22, 2, 6, darken(shirt, 0.8F)); // placket
        if (random.nextBoolean()) {
            image.fillRect(20, 29, 8, 2, darken(shirt, 0.55F));
        } else {
            image.fillRect(20, 28, 8, 1, accent);
        }

        paintArm(image, 44, 20, shirt, skin, slim);
        paintArm(image, 36, 52, shirt, skin, slim);
        paintLeg(image, 4, 20, pants, shoes);
        paintLeg(image, 20, 52, pants, shoes);

        if (random.nextInt(4) == 0) {
            image.fillRect(8, 8, 8, 1, accent);
        }
        if (random.nextInt(5) == 0) {
            image.fillRect(44, 20, 4, 1, accent);
            image.fillRect(36, 52, 4, 1, accent);
        }

        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("civitas",
                "skins/" + uuid.toString().replace('-', '_') + "_" + (slim ? "slim" : "wide")
                        + "_" + Integer.toHexString(jobId == null ? 0 : jobId.hashCode()));
        Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(image));
        return id;
    }

    /** Convert 0xAARRGGBB authoring colors to NativeImage's packed ABGR. */
    private static int rgba(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    private static void paintArm(NativeImage image, int u, int v, int shirt, int skin, boolean slim) {
        int width = slim ? 3 : 4;
        image.fillRect(u, v, width, 12, shirt);
        image.fillRect(u, v + 4, width, 6, skin);
        image.fillRect(u, v + 10, width, 2, darken(skin, 0.85F));
        image.fillRect(u - 4, v, 4, 12, shirt);
        image.fillRect(u + 4, v, 4, 12, shirt);
        image.fillRect(u, v - 4, 4, 4, shirt);
        image.fillRect(u + 4, v - 4, 4, 4, skin);
    }

    private static void paintLeg(NativeImage image, int u, int v, int pants, int shoes) {
        image.fillRect(u, v, 4, 12, pants);
        image.fillRect(u - 4, v, 4, 12, pants);
        image.fillRect(u + 4, v, 4, 12, pants);
        image.fillRect(u, v - 4, 4, 4, pants);
        image.fillRect(u + 4, v - 4, 4, 4, pants);
        image.fillRect(u, v + 9, 4, 3, shoes);
        image.fillRect(u - 4, v + 9, 4, 3, shoes);
        image.fillRect(u + 4, v + 9, 4, 3, shoes);
    }

    private static int jobAccent(String jobId) {
        if (jobId == null) {
            return 0xFF3C6E47;
        }
        if (jobId.contains("farmer")) {
            return 0xFF5E8C3A;
        }
        if (jobId.contains("builder")) {
            return 0xFFD9A441;
        }
        if (jobId.contains("hauler")) {
            return 0xFF4A78A8;
        }
        if (jobId.contains("miner")) {
            return 0xFFB06A2C;
        }
        if (jobId.contains("lumber")) {
            return 0xFF6B4A2A;
        }
        if (jobId.contains("merchant")) {
            return 0xFF8E4FA8;
        }
        return 0xFF3C6E47;
    }

    private static long seed(UUID uuid) {
        long hash = uuid.getMostSignificantBits() * 0x9E3779B97F4A7C15L
                ^ Long.rotateLeft(uuid.getLeastSignificantBits(), 31);
        hash ^= hash >>> 30;
        hash *= 0xBF58476D1CE4E5B9L;
        hash ^= hash >>> 27;
        hash *= 0x94D049BB133111EBL;
        return hash ^ (hash >>> 31);
    }

    private static int blend(int a, int b, float towardB) {
        float t = Math.max(0.0F, Math.min(1.0F, towardB));
        int aa = (a >>> 24) & 0xFF;
        int ar = a & 0xFF;
        int ag = (a >> 8) & 0xFF;
        int ab = (a >> 16) & 0xFF;
        int br = b & 0xFF;
        int bg = (b >> 8) & 0xFF;
        int bb = (b >> 16) & 0xFF;
        int r = Math.round(ar + (br - ar) * t);
        int g = Math.round(ag + (bg - ag) * t);
        int bl = Math.round(ab + (bb - ab) * t);
        return (aa << 24) | (bl << 16) | (g << 8) | r;
    }

    private static int darken(int color, float factor) {
        int a = (color >>> 24) & 0xFF;
        int r = (int) ((color & 0xFF) * factor);
        int g = (int) (((color >> 8) & 0xFF) * factor);
        int b = (int) (((color >> 16) & 0xFF) * factor);
        return (a << 24) | (Math.max(0, Math.min(255, b)) << 16)
                | (Math.max(0, Math.min(255, g)) << 8) | Math.max(0, Math.min(255, r));
    }
}
