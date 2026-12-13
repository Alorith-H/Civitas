package com.civitas.ai.mc.need;

import com.civitas.ai.need.NeedSignals;
import com.civitas.entity.CitizenEntity;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;

/** Reads day, weather and citizen condition into the pure need signals. */
public final class McNeedWorld {
    private McNeedWorld() {
    }

    public static boolean night(long dayTime) {
        long time = Math.floorMod(dayTime, 24000L);
        return time >= 13000L && time <= 23000L;
    }

    public static boolean exposed(boolean raining, boolean thundering) {
        return raining || thundering;
    }

    public static NeedSignals sample(long dayTime, boolean raining, boolean thundering,
                                    int hunger, int sleepiness, boolean danger) {
        int safeHunger = Math.max(0, Math.min(20, hunger));
        int safeSleep = Math.max(0, Math.min(100, sleepiness));
        boolean night = night(dayTime);
        if (night) {
            safeSleep = Math.max(safeSleep, 80);
        }
        return new NeedSignals(danger, safeHunger, safeSleep, exposed(raining, thundering),
                0, !danger, false, Set.of());
    }

    public static NeedSignals sample(ServerLevel level, CitizenEntity citizen) {
        if (level == null || citizen == null) {
            return NeedSignals.calm();
        }
        int hunger = Math.max(0, Math.min(20, citizen.hunger() * 20 / 100));
        int sleepiness = Math.max(0, Math.min(100, 100 - citizen.energy()));
        boolean danger = citizen.getHealth() > 0.0F && citizen.getHealth() < 6.0F;
        return sample(level.getDayTime(), level.isRaining(), level.isThundering(),
                hunger, sleepiness, danger);
    }
}
