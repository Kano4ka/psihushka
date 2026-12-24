package com.psihushka;

import net.minecraft.util.Formatting;

public enum PRarity {
	COMMON("обычная", Formatting.GRAY, 6),
	EPIC("эпичная", Formatting.LIGHT_PURPLE, 10),
	MYTHIC("мифичная", Formatting.GOLD, 12);

	public final String label;
	public final Formatting color;
	public final int minutes; // как часто выдаётся новая фобия этой редкости

	PRarity(String label, Formatting color, int minutes) {
		this.label = label;
		this.color = color;
		this.minutes = minutes;
	}
}
