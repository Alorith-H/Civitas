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
        tooltip.add(Component.literal("§7Civitas 城镇货币，不用绿宝石。"));
        tooltip.add(Component.literal("§7市民的工资和买卖记入各自的存款。"));
    }
}
