package com.civitas.item;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.util.List;

/** A paper note. Face value is in yuan; savings accounts are counted in the same unit. */
public final class NoteItem extends Item {
    private final int yuan;

    public NoteItem(int yuan, Properties properties) {
        super(properties);
        this.yuan = yuan;
    }

    public int yuan() {
        return yuan;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip,
                                TooltipFlag flag) {
        tooltip.add(Component.literal("§7面值 §f" + yuan + " 元§7。"));
        tooltip.add(Component.literal("§7城镇钞票。工资和买卖按元记入存款，金库里是这些实物钞票。"));
    }
}
