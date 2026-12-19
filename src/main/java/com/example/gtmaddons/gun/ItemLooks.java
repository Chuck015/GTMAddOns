package com.example.gtmaddons.gun;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomModelData;

/** What an item looks like, as text, for the dev log's Vehicles and Gun animations filters. */
final class ItemLooks {

	private ItemLooks() {}

	/** The things that pick an item's model: its id, item model and custom model data, e.g. "diamond_axe data[150.0]". */
	static String model(ItemStack stack) {
		if (stack.isEmpty()) return "(empty)";
		StringBuilder s = new StringBuilder(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath());
		Object model = stack.get(DataComponents.ITEM_MODEL);
		if (model != null && !String.valueOf(model).equals("minecraft:" + s)) s.append(" model=").append(model);
		CustomModelData data = stack.get(DataComponents.CUSTOM_MODEL_DATA);
		if (data != null) {
			if (!data.floats().isEmpty()) s.append(" data").append(data.floats());
			if (!data.flags().isEmpty()) s.append(" flags").append(data.flags());
			if (!data.strings().isEmpty()) s.append(" strings").append(data.strings());
			if (!data.colors().isEmpty()) s.append(" colors").append(data.colors());
		}
		if (stack.getMaxDamage() > 0 && stack.getDamageValue() > 0) s.append(" damage=").append(stack.getDamageValue());
		return s.toString();
	}

	/** The model, count and name, then everything the server set on the item. */
	static String full(ItemStack stack) {
		if (stack.isEmpty()) return "(empty)";
		return model(stack) + " x" + stack.getCount() + " " + DevLogger.describe(stack.getHoverName()) + " " + stack.getComponentsPatch();
	}
}
