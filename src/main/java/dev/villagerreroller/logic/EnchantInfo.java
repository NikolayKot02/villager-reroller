package dev.villagerreroller.logic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Menu extras for each enchantment: the item used as its icon and a one-line description for the hover tooltip.
 * Plain Java (item ids as strings) so it can be unit tested; the menu turns the ids into real items and falls back
 * to an enchanted book for anything unknown (enchantments from other mods).
 */
public final class EnchantInfo {

    private EnchantInfo() {
    }

    public static final String FALLBACK_ICON = "minecraft:enchanted_book";

    private record Info(String icon) {
    }

    private static final Map<String, Info> VANILLA = new HashMap<>();
    private static final Map<EnchantGroups.Group, String> GROUP_ICONS = new HashMap<>();

    private static void put(String id, String icon) {
        VANILLA.put("minecraft:" + id, new Info("minecraft:" + icon));
    }

    static {
        // Universal
        put("mending", "experience_bottle");
        put("unbreaking", "anvil");
        // Swords & axes
        put("sharpness", "diamond_sword");
        put("smite", "bone");
        put("bane_of_arthropods", "spider_eye");
        put("knockback", "piston");
        put("fire_aspect", "fire_charge");
        put("looting", "gold_ingot");
        put("sweeping_edge", "iron_sword");
        // Tools
        put("efficiency", "diamond_pickaxe");
        put("silk_touch", "grass_block");
        put("fortune", "diamond");
        // Armor
        put("protection", "iron_chestplate");
        put("fire_protection", "blaze_powder");
        put("blast_protection", "tnt");
        put("projectile_protection", "shield");
        put("thorns", "cactus");
        put("respiration", "turtle_helmet");
        put("aqua_affinity", "prismarine_shard");
        put("swift_sneak", "sculk_sensor");
        put("feather_falling", "feather");
        put("depth_strider", "nautilus_shell");
        put("frost_walker", "blue_ice");
        put("soul_speed", "soul_sand");
        // Bow
        put("power", "bow");
        put("punch", "slime_ball");
        put("flame", "flint_and_steel");
        put("infinity", "arrow");
        // Crossbow
        put("multishot", "firework_rocket");
        put("piercing", "spectral_arrow");
        put("quick_charge", "sugar");
        // Trident
        put("loyalty", "lead");
        put("riptide", "water_bucket");
        put("channeling", "lightning_rod");
        put("impaling", "trident");
        // Mace
        put("density", "heavy_core");
        put("breach", "iron_bars");
        put("wind_burst", "wind_charge");
        // Spear
        put("lunge", "diamond_spear");
        // Fishing rod
        put("luck_of_the_sea", "rabbit_foot");
        put("lure", "cod");
        // Curses
        put("binding_curse", "carved_pumpkin");
        put("vanishing_curse", "glass_bottle");

        GROUP_ICONS.put(EnchantGroups.Group.UNIVERSAL, "minecraft:experience_bottle");
        GROUP_ICONS.put(EnchantGroups.Group.MELEE, "minecraft:diamond_sword");
        GROUP_ICONS.put(EnchantGroups.Group.TOOLS, "minecraft:diamond_pickaxe");
        GROUP_ICONS.put(EnchantGroups.Group.ARMOR, "minecraft:diamond_chestplate");
        GROUP_ICONS.put(EnchantGroups.Group.HELMET, "minecraft:diamond_helmet");
        GROUP_ICONS.put(EnchantGroups.Group.LEGGINGS, "minecraft:diamond_leggings");
        GROUP_ICONS.put(EnchantGroups.Group.BOOTS, "minecraft:diamond_boots");
        GROUP_ICONS.put(EnchantGroups.Group.BOW, "minecraft:bow");
        GROUP_ICONS.put(EnchantGroups.Group.CROSSBOW, "minecraft:crossbow");
        GROUP_ICONS.put(EnchantGroups.Group.TRIDENT, "minecraft:trident");
        GROUP_ICONS.put(EnchantGroups.Group.MACE, "minecraft:mace");
        GROUP_ICONS.put(EnchantGroups.Group.SPEAR, "minecraft:iron_spear");
        GROUP_ICONS.put(EnchantGroups.Group.FISHING, "minecraft:fishing_rod");
        GROUP_ICONS.put(EnchantGroups.Group.CURSES, "minecraft:wither_rose");
        GROUP_ICONS.put(EnchantGroups.Group.OTHER, FALLBACK_ICON);
    }

    /** Item id used as the enchantment's icon. */
    public static String icon(String enchantId) {
        Info i = VANILLA.get(enchantId);
        return i != null ? i.icon() : FALLBACK_ICON;
    }

    public static String groupIcon(EnchantGroups.Group g) {
        return GROUP_ICONS.getOrDefault(g, FALLBACK_ICON);
    }

    /** One-line description (from the language file), or a note naming the mod that adds it. */
    public static String description(String enchantId) {
        if (VANILLA.containsKey(enchantId)) {
            return Tr.t("villagerreroller.enchant." + enchantId.substring("minecraft:".length()));
        }
        int colon = enchantId == null ? -1 : enchantId.indexOf(':');
        String mod = colon > 0 ? enchantId.substring(0, colon) : Tr.t("villagerreroller.enchant.another_mod");
        return Tr.t("villagerreroller.enchant.added_by", mod);
    }

    /** I, II, III ... X; plain numbers above that. */
    public static String roman(int n) {
        String[] r = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
        return n >= 1 && n <= 10 ? r[n] : String.valueOf(n);
    }

    /** Splits text into lines of at most {@code width} characters, breaking at spaces. */
    public static List<String> wrap(String text, int width) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            if (line.length() > 0 && line.length() + 1 + word.length() > width) {
                out.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(word);
        }
        if (line.length() > 0) {
            out.add(line.toString());
        }
        return out;
    }
}
