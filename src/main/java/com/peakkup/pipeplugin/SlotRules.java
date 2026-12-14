package com.peakkup.pipeplugin;

import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * กฎ "ช่องไหนมีหน้าที่อะไร" ของกล่องที่ช่องไม่เท่ากัน — ให้ท่อใส่/ดูดของแบบเดียวกับ hopper ใน vanilla
 * ({@code WorldlyContainer#getSlotsForFace} / {@code canPlaceItem} / {@code canTakeItemThroughFace})
 *
 * <p>ทำไมต้องมี: เดิมท่อใส่ของด้วย {@code Inventory#addItem} และดูดด้วย {@link InventoryOps#removeUpTo}
 * ซึ่งมองทุกช่องเท่ากันหมด ใช้กับ chest ได้ แต่กับกล่องพวกนี้พัง:
 * <ul>
 *   <li><b>เตา</b> (furnace / smoker / blast furnace) — ช่องวัตถุดิบเต็มแล้วแร่ล้นลงช่องเชื้อเพลิงและ
 *       ช่องผลลัพธ์ เตาหยุดทำงาน, ถ่านที่ส่งมาลงช่องวัตถุดิบแทนช่องเชื้อเพลิง, ดูดจากเตาได้ของดิบก่อนผลลัพธ์</li>
 *   <li><b>แท่นปรุงยา</b> — ของอะไรก็ได้ลงช่องขวด</li>
 *   <li><b>crafter</b> (1.20.3+) — addItem ยัดลงช่องที่ผู้เล่นปิดไว้ และ setItem ของ vanilla จะ
 *       "เปิดช่องนั้นคืน" ผังสูตรที่ผู้เล่นตั้งไว้พังทันที</li>
 * </ul>
 *
 * <p>คลาสนี้เป็นตรรกะล้วน (รับ array ของ ItemStack + ช่องที่ปิด) ไม่แตะ inventory/บล็อกจริง
 * จึงเทสต์ได้โดยไม่ต้องมีเซิร์ฟเวอร์ — การอ่านกล่องจริงอยู่ที่ {@link ContainerAccess}
 * และการเขียนลงช่องอยู่ที่ {@link InventoryOps}; กล่องอื่นทั้งหมด ({@link Kind#GENERIC}) ใช้ทางเดิมทุกอย่าง
 *
 * <p>เลขช่องยึดตาม vanilla (ตรวจจาก bytecode ของ Paper 26.3 แล้ว): เตา 0 = วัตถุดิบ, 1 = เชื้อเพลิง,
 * 2 = ผลลัพธ์; แท่นปรุงยา 0-2 = ขวด, 3 = วัตถุดิบ, 4 = blaze powder; crafter 0-8 = ตาราง 3x3
 *
 * <p>การจับคู่ "ของชนิดเดียวกัน" ที่นี่ใช้ {@code isSimilar} เป๊ะเสมอเหมือน {@link InventoryOps} (§4.1e)
 */
final class SlotRules {

    /** จำนวนช่องของ crafter (ตาราง 3x3) */
    static final int CRAFTER_SLOTS = 9;

    private SlotRules() {
    }

    /** ชนิดของผังช่อง */
    enum Kind {
        /** ทุกช่องเท่ากัน: chest, barrel, shulker, hopper, dropper, dispenser, กล่องของปลั๊กอิน — ใช้ทางเดิมทั้งหมด */
        GENERIC,
        /** furnace / smoker / blast furnace */
        FURNACE,
        /** brewing stand */
        BREWING,
        /** crafter (1.20.3+) */
        CRAFTER
    }

    /**
     * ผังช่องของกล่องหนึ่งใบ ณ ตอนที่อ่าน
     *
     * @param disabled ช่องที่ผู้เล่นปิดไว้ (crafter เท่านั้น) — {@code null} = อ่านไม่ได้
     *                 ซึ่งต้องแปลว่า "ใส่อะไรไม่ได้เลย" (ถ้าเดาว่าเปิดหมด แล้วไปยัดลงช่องที่ปิดอยู่
     *                 vanilla จะเปิดช่องนั้นคืน = ผังสูตรของผู้เล่นพัง ซึ่งแก้คืนให้ไม่ได้)
     */
    record Layout(Kind kind, boolean[] disabled) {

        static final Layout GENERIC = new Layout(Kind.GENERIC, null);

        static Layout of(Kind kind) {
            return kind == Kind.GENERIC ? GENERIC : new Layout(kind, null);
        }

        /** true = ช่องมีหน้าที่ ต้องใช้กฎของคลาสนี้แทน addItem / การดูดทุกช่อง */
        boolean slotted() {
            return kind != Kind.GENERIC;
        }
    }

    // ------------------------------------------------------------------
    // จำแนกชนิด — เทียบด้วย "ชื่อ" เพราะ CRAFTER ไม่มีใน API 1.20.1 ที่เรา compile
    // ------------------------------------------------------------------

    /** ชนิดผังจาก InventoryType ของกล่อง (ตรงกับ tile entity จริง — เชื่อได้มากที่สุด) */
    static Kind kindOf(InventoryType type) {
        return type == null ? Kind.GENERIC : kindOfInventory(type.name());
    }

    static Kind kindOfInventory(String typeName) {
        if (typeName == null) {
            return Kind.GENERIC;
        }
        return switch (typeName) {
            case "FURNACE", "SMOKER", "BLAST_FURNACE" -> Kind.FURNACE;
            case "BREWING" -> Kind.BREWING;
            case "CRAFTER" -> Kind.CRAFTER;
            default -> Kind.GENERIC;
        };
    }

    /** ชนิดผังจาก Material ของบล็อก — ใช้ตอนไม่มี inventory ในมือ (คัดชนิดของตั้งแต่ฝั่งต้นทาง) */
    static Kind kindOf(Material block) {
        return block == null ? Kind.GENERIC : kindOfBlock(block.name());
    }

    static Kind kindOfBlock(String blockName) {
        if (blockName == null) {
            return Kind.GENERIC;
        }
        return switch (blockName) {
            case "FURNACE", "SMOKER", "BLAST_FURNACE" -> Kind.FURNACE;
            case "BREWING_STAND" -> Kind.BREWING;
            case "CRAFTER" -> Kind.CRAFTER;
            default -> Kind.GENERIC;
        };
    }

    // ------------------------------------------------------------------
    // ของแต่ละกลุ่ม
    // ------------------------------------------------------------------

    /** ของที่ลงช่องขวดของแท่นปรุงยาได้ (vanilla tag brewing_potion_inputs) */
    private static final Set<Material> BOTTLES = Collections.unmodifiableSet(EnumSet.of(
            Material.POTION, Material.SPLASH_POTION, Material.LINGERING_POTION, Material.GLASS_BOTTLE));

    /** วัตถุดิบปรุงยาของ vanilla ที่มีมาตั้งแต่ก่อน 1.21 */
    static final String[] INGREDIENT_NAMES = {
            "NETHER_WART", "REDSTONE", "GLOWSTONE_DUST", "FERMENTED_SPIDER_EYE", "GUNPOWDER",
            "DRAGON_BREATH", "SUGAR", "RABBIT_FOOT", "GLISTERING_MELON_SLICE", "SPIDER_EYE",
            "PUFFERFISH", "MAGMA_CREAM", "GOLDEN_CARROT", "BLAZE_POWDER", "GHAST_TEAR",
            "TURTLE_HELMET", "PHANTOM_MEMBRANE"
    };

    /**
     * วัตถุดิบชุดที่เพิ่มใน 1.21 (ยา Wind Charged / Oozing / Infested / Weaving)
     *
     * <p>STONE / SLIME_BLOCK / COBWEB เป็นบล็อกที่มีมาตั้งแต่ก่อนนั้นนานแล้ว ถ้า resolve ทีละชื่อเฉย ๆ
     * เซิร์ฟ 1.20.x จะรับหินลงช่องวัตถุดิบทั้งที่ไม่มีสูตร (หินค้างช่องนั้นจนผู้เล่นมาหยิบออกเอง เพราะท่อ
     * ดูดช่องวัตถุดิบออกไม่ได้) จึงรับทั้งชุดก็ต่อเมื่อ {@link #INGREDIENTS_1_21_MARKER} มีอยู่จริง
     */
    static final String[] INGREDIENT_NAMES_1_21 = {"BREEZE_ROD", "SLIME_BLOCK", "STONE", "COBWEB"};

    /**
     * ไอเทมที่มีครั้งแรกใน 1.21 ตัวจริง = สูตรชุดข้างบนเปิดอยู่แน่ — <b>ห้ามใช้ BREEZE_ROD</b>: บน 1.20.5/1.20.6
     * มันอยู่ใน enum Material ในฐานะไอเทมทดลอง (update_1_21) แม้โลกจะไม่ได้เปิดการทดลองนั้น ซึ่งสูตรยาชุดนี้ก็ไม่มี
     * ท่อจะยัดหินลงแท่นปรุงยาจนตัน; แผ่นเสียง Creator เพิ่งมาใน 1.21 (ไม่เคยเป็นไอเทมทดลองของ 1.20.x)
     */
    static final String INGREDIENTS_1_21_MARKER = "MUSIC_DISC_CREATOR";

    /** วัตถุดิบที่เซิร์ฟเวอร์ตัวนี้รู้จัก — อะไรที่ไม่อยู่ในนี้ถูกปฏิเสธ (fail closed: ค้างต้นทาง/ไป output อื่น) */
    private static final Set<Material> INGREDIENTS =
            brewingIngredients(INGREDIENT_NAMES, INGREDIENTS_1_21_MARKER, INGREDIENT_NAMES_1_21);

    /**
     * แปลงชื่อเป็น Material ตอน runtime ({@link Material#getMaterial}) — ชื่อที่เซิร์ฟเวอร์นี้ไม่มีถูกข้าม
     * ชุด {@code gated} ถูกรับก็ต่อเมื่อ {@code marker} มีอยู่จริงบนเซิร์ฟเวอร์นี้
     */
    static Set<Material> brewingIngredients(String[] names, String marker, String[] gated) {
        Set<Material> set = EnumSet.noneOf(Material.class);
        addKnown(set, names);
        if (marker != null && Material.getMaterial(marker) != null) {
            addKnown(set, gated);
        }
        return Collections.unmodifiableSet(set);
    }

    private static void addKnown(Set<Material> set, String[] names) {
        for (String name : names) {
            Material m = Material.getMaterial(name);
            if (m != null) {
                set.add(m);
            }
        }
    }

    static boolean isBottle(Material type) {
        return type != null && BOTTLES.contains(type);
    }

    static boolean isBrewingIngredient(Material type) {
        return type != null && INGREDIENTS.contains(type);
    }

    /** ลงช่องเชื้อเพลิงของเตาได้ไหม (ไม่ดูของในช่อง): เชื้อเพลิง หรือถังเปล่า (vanilla ใช้ตากฟองน้ำเปียก) */
    static boolean fitsFurnaceFuelSlot(Material type) {
        return type != null && (type.isFuel() || type == Material.BUCKET);
    }

    // ------------------------------------------------------------------
    // คัดจาก Material + ด้านล้วน ๆ (ใช้ตอน extract — §4.1f)
    // ------------------------------------------------------------------

    /**
     * ของชิ้นนี้ "มีทางเข้า" กล่องที่เป็นบล็อกชนิดนี้ผ่านด้าน {@code entry} ได้ไหม — ไม่ดูของในช่อง
     *
     * <p>ใช้คัดชนิดของตั้งแต่ฝั่งต้นทางแบบเดียวกับกฎ shulker (§4.1f) ตอบได้จาก Material ที่ค้นท่อไว้
     * จึงใช้ได้แม้ปลายทางอยู่คนละ region บน Folia — ไม่งั้นเครื่องคัดแยกที่มีเตาเป็นปลายทางจะดูด
     * ของที่ไม่มีทางลงเตาออกมาแล้วคืนกลับวนทุก pulse
     *
     * <p>{@code entry == null} = ไม่รู้ด้าน → ถามว่า "มีด้านไหนรับได้บ้างไหม";
     * crafter ตัดสินจาก Material ไม่ได้ (ต้องรู้ว่าช่องไหนถูกปิด) → ปล่อยผ่านให้ด่านถัดไปตัดสิน
     */
    static boolean canEnter(Material destBlock, BlockFace entry, ItemStack item) {
        return canEnter(kindOf(destBlock), entry, item);
    }

    static boolean canEnter(Kind kind, BlockFace entry, ItemStack item) {
        if (item == null) {
            return true;
        }
        Material type = item.getType();
        switch (kind) {
            case FURNACE:
                // ด้านบน = ช่องวัตถุดิบ รับทุกอย่าง; ด้านอื่น = ช่องเชื้อเพลิงเท่านั้น
                return entry == null || entry == BlockFace.UP || fitsFurnaceFuelSlot(type);
            case BREWING: {
                boolean bottle = isBottle(type);
                boolean ingredient = isBrewingIngredient(type); // blaze powder ก็เป็นวัตถุดิบด้วย
                if (entry == null) {
                    return bottle || ingredient;
                }
                if (entry == BlockFace.UP) {
                    return ingredient;
                }
                if (entry == BlockFace.DOWN) {
                    return bottle || ingredient;
                }
                return bottle || type == Material.BLAZE_POWDER;
            }
            default:
                return true;
        }
    }

    // ------------------------------------------------------------------
    // ใส่ของ
    // ------------------------------------------------------------------

    private static final int[] NONE = {};

    /**
     * ช่องที่รับของผ่านด้านนี้ ตามลำดับที่ hopper ลอง ({@code getSlotsForFace})
     * — เตา/แท่นปรุงยาที่ไม่รู้ด้าน ({@code null}) ไม่มีช่องให้เลย (ไม่รู้ว่าควรเข้าช่องไหน = ไม่ใส่)
     */
    static int[] insertSlots(Kind kind, BlockFace entry) {
        return switch (kind) {
            // vanilla ด้านล่าง = {2, 1} แต่ช่อง 2 ไม่รับอะไรเลย จึงเหลือ {1} เท่ากับด้านข้าง
            case FURNACE -> entry == null ? NONE : entry == BlockFace.UP ? new int[]{0} : new int[]{1};
            case BREWING -> entry == null ? NONE
                    : entry == BlockFace.UP ? new int[]{3}
                    : entry == BlockFace.DOWN ? new int[]{0, 1, 2, 3}
                    : new int[]{0, 1, 2, 4};
            // crafter ไม่ใช่ WorldlyContainer: hopper ทุกด้านลองทุกช่อง แล้วให้ canPlaceItem เป็นคนเลือก
            case CRAFTER -> new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8};
            default -> NONE; // กล่องทั่วไปไม่ใช้ทางนี้ (ใช้ addItem)
        };
    }

    /**
     * วางแผนใส่ proto จำนวน amount ชิ้นผ่านด้าน entry — <b>จำลองทีละชิ้น</b>แบบที่ hopper ทำ
     *
     * <p>ทีละชิ้นจำเป็นเพราะกฎบางข้อขึ้นกับสภาพช่องที่เปลี่ยนไปหลังวางชิ้นก่อนหน้า: ช่องขวดรับได้ช่องละ
     * ชิ้นเดียว (ต้องว่าง), ถังเปล่าลงช่องเชื้อเพลิงได้ใบเดียว, และ crafter กระจายของไปช่องที่มีน้อยกว่าก่อน
     * จำนวนรอบถูกจำกัดด้วยความจุจริง (หยุดทันทีเมื่อไม่มีช่องไหนรับ)
     *
     * @param slotCap ขนาดกองสูงสุดต่อช่อง ({@link InventoryOps#slotCap})
     * @return จำนวนที่จะเพิ่มลงแต่ละช่อง (ยาวเท่า contents) — ผลรวม = จำนวนที่ใส่ได้; ไม่แตะ contents
     */
    static int[] planInsert(Layout layout, BlockFace entry, ItemStack proto, int amount,
                            ItemStack[] contents, int slotCap) {
        Kind kind = layout.kind();
        boolean[] disabled = layout.disabled();
        return simulate(proto, amount, contents, slotCap, insertSlots(kind, entry),
                (slot, s) -> canPlace(kind, slot, proto, s, disabled));
    }

    /** มีที่ให้ proto อย่างน้อย 1 ชิ้นผ่านด้าน entry ไหม (ใช้กฎเดียวกับ {@link #planInsert}) */
    static boolean fits(Layout layout, BlockFace entry, ItemStack proto, ItemStack[] contents, int slotCap) {
        return total(planInsert(layout, entry, proto, 1, contents, slotCap)) > 0;
    }

    /** vanilla {@code canPlaceItem} ของช่องนี้ ตามสภาพช่องตอนนี้ */
    private static boolean canPlace(Kind kind, int slot, ItemStack item, Slots s, boolean[] disabled) {
        Material type = item.getType();
        if (type == null) {
            return false;
        }
        switch (kind) {
            case FURNACE:
                if (slot == 0) {
                    return true; // ช่องวัตถุดิบรับทุกอย่าง (vanilla ก็ไม่เช็คว่าเผาได้ไหม)
                }
                if (slot == 1) {
                    // ถังเปล่าใส่ได้ใบเดียว (ช่องที่มีถังอยู่แล้วห้าม) — ใช้ตากฟองน้ำเปียกแบบ vanilla
                    return type.isFuel() || (type == Material.BUCKET && !s.holds(1, Material.BUCKET));
                }
                return false; // ช่องผลลัพธ์ห้ามใส่เด็ดขาด
            case BREWING:
                if (slot >= 0 && slot <= 2) {
                    return isBottle(type) && s.empty(slot); // ช่องละชิ้นเดียว
                }
                if (slot == 3) {
                    return isBrewingIngredient(type);
                }
                return slot == 4 && type == Material.BLAZE_POWDER;
            case CRAFTER:
                return crafterAccepts(slot, s, disabled);
            default:
                return true;
        }
    }

    /**
     * vanilla {@code CrafterBlockEntity#canPlaceItem}: ช่องไม่ถูกปิด, ยังไม่เต็มกอง, และว่าง —
     * หรือไม่มีช่องถัดไป (ที่ไม่ถูกปิด) ที่ว่างหรือมีของชนิดเดียวกันน้อยกว่า ({@code smallerStackExist})
     * ผลคือของถูกเกลี่ยทั่วตารางทีละชั้น แบบเดียวกับ hopper ที่ป้อน crafter
     */
    private static boolean crafterAccepts(int slot, Slots s, boolean[] disabled) {
        if (disabled == null || slot < 0 || slot >= disabled.length || disabled[slot]) {
            return false; // อ่านช่องที่ปิดไม่ได้ / ช่องที่ปิด -> ห้ามแตะ
        }
        if (s.empty(slot)) {
            return true;
        }
        int count = s.count[slot];
        if (count >= s.item[slot].getMaxStackSize()) {
            return false;
        }
        return !smallerStackExist(count, s.item[slot], slot, s, disabled);
    }

    private static boolean smallerStackExist(int count, ItemStack stack, int slot, Slots s, boolean[] disabled) {
        for (int k = slot + 1; k < CRAFTER_SLOTS && k < s.item.length; k++) {
            if (k >= disabled.length || disabled[k]) {
                continue;
            }
            if (s.empty(k)) {
                return true;
            }
            if (s.count[k] < count && same(s.item[k], stack)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // ดูดของ — sticky piston ของเราดูดแบบ hopper "ใต้กล่อง" เสมอ (vanilla ให้ดูดได้ทางด้านล่างเท่านั้น)
    // ไม่ว่า piston จะติดด้านไหน
    // ------------------------------------------------------------------

    /**
     * ช่องที่ท่อ "อาจ" ดูดได้ เรียงตามลำดับที่ hopper ใต้กล่องดูด ({@code getSlotsForFace(DOWN)})
     * — {@code null} = ทุกช่องจากช่องแรก (กล่องทั่วไปและ crafter: เหมือนเดิม)
     */
    static int[] extractOrder(Kind kind) {
        return switch (kind) {
            case FURNACE -> new int[]{2, 1}; // ผลลัพธ์ก่อน แล้วค่อยถังในช่องเชื้อเพลิง
            case BREWING -> new int[]{0, 1, 2, 3};
            default -> null;
        };
    }

    /** vanilla {@code canTakeItemThroughFace(slot, item, DOWN)} */
    static boolean canExtract(Kind kind, int slot, ItemStack item) {
        Material type = item == null ? null : item.getType();
        return switch (kind) {
            // ช่องเชื้อเพลิง: ได้แค่ถัง (ถังเปล่าที่ลาวาเผาหมด / ถังน้ำจากการตากฟองน้ำ) ถ่านห้ามแตะ
            case FURNACE -> slot == 2 || (slot == 1 && (type == Material.BUCKET || type == Material.WATER_BUCKET));
            // ช่องวัตถุดิบ: ได้แค่ขวดเปล่าที่ dragon's breath เหลือทิ้งไว้; ช่อง blaze powder ห้ามแตะ
            case BREWING -> (slot >= 0 && slot <= 2) || (slot == 3 && type == Material.GLASS_BOTTLE);
            default -> true;
        };
    }

    /** ช่องที่ดูด proto ออกได้จริง ตามลำดับ — {@code null} = ทุกช่อง (ส่งต่อให้ {@link InventoryOps#removeUpTo}) */
    static int[] removableSlots(Kind kind, ItemStack proto) {
        int[] order = extractOrder(kind);
        if (order == null) {
            return null;
        }
        int[] out = new int[order.length];
        int n = 0;
        for (int slot : order) {
            if (canExtract(kind, slot, proto)) {
                out[n++] = slot;
            }
        }
        return Arrays.copyOf(out, n);
    }

    // ------------------------------------------------------------------
    // คืนของเข้าต้นทาง (ส่วนที่คืน "ช่องเดิม" ไม่ได้)
    // ------------------------------------------------------------------

    /**
     * วางแผนคืนของเข้าต้นทางที่ช่องมีหน้าที่ — ใช้เฉพาะช่องที่ของชิ้นนี้ "กลับเข้าไปได้ถูกกฎ" ({@link #homeSlots})
     *
     * <p>addItem จะยัดลงช่องไหนก็ได้: ผลลัพธ์ของเตาไปลงช่องวัตถุดิบ (เตาตัน), ยาลงช่องวัตถุดิบ, ของลงช่องที่
     * ปิดไว้ของ crafter (ช่องถูกเปิดคืน) จึงจำกัดไว้ที่ช่องประจำของของชิ้นนั้น ส่วน crafter ใช้กฎเดียวกับตอนใส่
     * (ไม่แตะช่องที่ปิด) — ที่เหลือผู้เรียก drop ตามเดิม ทางนี้ใช้หลังคืน "ช่องเดิม" ไม่ได้แล้วเท่านั้น
     */
    static int[] planReturn(Layout layout, ItemStack proto, int amount, ItemStack[] contents, int slotCap) {
        Kind kind = layout.kind();
        if (kind == Kind.CRAFTER) {
            return planInsert(layout, null, proto, amount, contents, slotCap);
        }
        return simulate(proto, amount, contents, slotCap, homeSlots(kind, proto),
                (slot, s) -> kind != Kind.BREWING || s.empty(slot)); // ช่องขวด: ช่องละชิ้น ต้องว่าง
    }

    /**
     * ช่องประจำของของชิ้นนี้ในเตา/แท่นปรุงยา: ที่ที่มันอยู่ได้ตามหน้าที่ของช่อง และท่อดูดกลับออกมาได้อีก
     * <ul>
     *   <li>เตา: ถัง/ถังน้ำ → ช่องเชื้อเพลิง, อย่างอื่น → ช่องผลลัพธ์ (ไม่มีวันลงช่องวัตถุดิบ)</li>
     *   <li>แท่นปรุงยา: ขวด/ยา → ช่องขวด (ไม่ลงช่องวัตถุดิบ ไม่งั้นแท่นจะใส่วัตถุดิบไม่ได้จนกว่าจะดูดออก),
     *       อย่างอื่นไม่มีช่องประจำ → drop</li>
     * </ul>
     */
    static int[] homeSlots(Kind kind, ItemStack item) {
        Material type = item == null ? null : item.getType();
        return switch (kind) {
            case FURNACE -> type == Material.BUCKET || type == Material.WATER_BUCKET ? new int[]{1} : new int[]{2};
            case BREWING -> isBottle(type) ? new int[]{0, 1, 2} : NONE;
            default -> NONE;
        };
    }

    // ------------------------------------------------------------------
    // การจำลอง
    // ------------------------------------------------------------------

    /** กฎว่าช่องนี้รับของชิ้นถัดไปได้ไหม ตามสภาพช่องตอนนี้ */
    @FunctionalInterface
    private interface SlotTest {
        boolean accepts(int slot, Slots s);
    }

    /** สภาพช่องระหว่างจำลอง: ของในช่อง (null = ว่าง) + จำนวน — ไม่แก้ ItemStack ของกล่องจริง */
    private static final class Slots {
        final ItemStack[] item;
        final int[] count;

        Slots(ItemStack[] contents) {
            item = new ItemStack[contents.length];
            count = new int[contents.length];
            for (int i = 0; i < contents.length; i++) {
                ItemStack s = contents[i];
                if (s != null && s.getType() != Material.AIR && s.getAmount() > 0) {
                    item[i] = s;
                    count[i] = s.getAmount();
                }
            }
        }

        boolean empty(int slot) {
            return item[slot] == null;
        }

        boolean holds(int slot, Material type) {
            return slot < item.length && item[slot] != null && item[slot].getType() == type;
        }
    }

    /**
     * วางทีละชิ้น: ไล่ช่องตามลำดับ ช่องแรกที่กฎยอม และ (ว่าง หรือมีของชนิดเดียวกันเป๊ะที่ยังไม่เต็มกอง)
     * ได้ของไป — แบบเดียวกับ {@code HopperBlockEntity#tryMoveInItem} ที่ต้องผ่านทั้ง canPlaceItem และ
     * การรวมกอง ถ้าไม่มีช่องไหนรับ ชิ้นที่เหลือก็เจอสภาพเดิมเป๊ะ จึงหยุดได้ทันที
     */
    private static int[] simulate(ItemStack proto, int amount, ItemStack[] contents, int slotCap,
                                  int[] slots, SlotTest rule) {
        int[] add = new int[contents.length];
        if (proto == null || amount <= 0 || slots.length == 0) {
            return add;
        }
        Slots s = new Slots(contents);
        int cap = Math.max(1, slotCap);
        place:
        for (int n = 0; n < amount; n++) {
            for (int slot : slots) {
                if (slot < 0 || slot >= contents.length || !rule.accepts(slot, s)) {
                    continue;
                }
                if (s.empty(slot)) {
                    s.item[slot] = proto;
                    s.count[slot] = 1;
                    add[slot]++;
                    continue place;
                }
                if (s.count[slot] < cap && same(s.item[slot], proto)) {
                    s.count[slot]++;
                    add[slot]++;
                    continue place;
                }
            }
            break;
        }
        return add;
    }

    static int total(int[] plan) {
        int sum = 0;
        for (int n : plan) {
            sum += n;
        }
        return sum;
    }

    private static boolean same(ItemStack a, ItemStack b) {
        return a != null && b != null && a.isSimilar(b);
    }
}
