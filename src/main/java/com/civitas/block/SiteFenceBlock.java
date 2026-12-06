package com.civitas.block;

import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;

/** Yellow-and-black site hoarding. Placed by the town, not crafted from a vanilla fence. */
public final class SiteFenceBlock extends FenceBlock {
    public SiteFenceBlock(BlockBehaviour.Properties properties) {
        super(properties);
    }
}
