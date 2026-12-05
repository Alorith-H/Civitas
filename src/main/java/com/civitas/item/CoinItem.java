package com.civitas.item;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.util.List;

/** The town's own currency. Citizens keep their coins in a personal savings account. */
public final class CoinItem extends Item {
    public CoinItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip,
                                TooltipFlag flag) {
        tooltip.add(Component.literal("§7旧市民币，面值 1 元。"));
        tooltip.add(Component.literal("§7收付时会换成 1 元钞票。请改用 1/5/10/20/100 元钞票。"));
    }
}
