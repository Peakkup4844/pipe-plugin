package com.peakkup.pipeplugin;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * จุด<b>เดียว</b>ที่ตัดสินว่า "ท่อแตะ container ตัวนี้ได้ไหม" และคืน inventory ที่ใช้ได้จริง
 *
 * <p>เดิมตรรกะนี้ถูกเขียนซ้ำสองที่ (ตอนค้นท่อ กับ ตอนย้ายของ) ซึ่งเสี่ยงจะเพี้ยนไปคนละทาง
 * รวมไว้ที่นี่เพื่อให้ "กล่องที่ค้นเจอ" กับ "กล่องที่ยอมเขียนลงไป" เป็นชุดเดียวกันเสมอ
 *
 * <p>ลำดับการตรวจเรียงจากถูกไปแพง และจาก "ปฏิเสธชัด ๆ" ไป "ปฏิเสธเพราะไม่ไว้ใจ":
 * <ol>
 *   <li>material อยู่ใน {@code allowed-containers} ไหม (ไม่ต้องสร้าง BlockState = ถูกที่สุด)</li>
 *   <li>เคยจับได้ว่ากล่องนี้ "นับของไม่ตรง" มาก่อนไหม ({@link #distrust(Location)})</li>
 *   <li>เป็น {@link Container} จริงไหม</li>
 *   <li>เป็นกล่องที่ปลั๊กอินอื่นถือของจริงไว้เองไหม (ถาม API ของปลั๊กอินนั้น)</li>
 *   <li>inventory ที่ได้เป็นของเซิร์ฟเวอร์เองไหม (ตาข่ายกันพลาดแบบไม่ผูกกับปลั๊กอินใด)</li>
 * </ol>
 *
 * <p>ถือกฎ "ปลายทางรับอะไรได้" ทั้งหมดด้วย: ชนิดของ ({@link #acceptsType} / {@link #canHold}),
 * ที่ว่าง ({@link #hasRoomFor}) และช่องที่ของต้องลงสำหรับกล่องที่ช่องมีหน้าที่ — เตา / แท่นปรุงยา / crafter
 * ({@link #layoutOf} + {@link SlotRules})
 *
 * <p>ทุกอย่างที่อ่านบล็อก/inventory ต้องถูกเรียกบนเธรดของ region ที่เป็นเจ้าของตำแหน่งนั้น (Folia)
 * ส่วน blacklist ใช้ {@link ConcurrentHashMap} จึงเขียน/อ่านข้าม region ได้
 */
public final class ContainerAccess {

    private final PipeConfig config;
    private final ExternalStorageGuard storageGuard;

    /**
     * ตำแหน่งกล่องที่ "พิสูจน์แล้วว่านับของไม่ตรง" ระหว่างรันจริง — ห้ามแตะอีกจนกว่าจะรีสตาร์ต
     *
     * <p>นี่คือชั้นสุดท้ายที่ทำให้ความเสียหายของกล่องแปลก ๆ ที่ทั้งสองชั้นแรกจับไม่ได้
     * <b>มีขอบเขตจำกัด</b>: อย่างมากที่สุดคือรอบเดียว (≤ items-per-cycle ชิ้น) ต่อกล่องหนึ่งใบ
     * ต่อการรันเซิร์ฟเวอร์หนึ่งครั้ง แทนที่จะเสียหายทุก pulse ไปเรื่อย ๆ
     *
     * <p>เก็บเป็นสตริงแทน {@link Location} เพราะ {@code Location.equals} รวม yaw/pitch ด้วย
     * และเพื่อไม่ถือ reference ของ World ไว้ (กัน world unload แล้วปล่อยหน่วยความจำไม่ได้)
     */
    private final Set<String> distrusted = ConcurrentHashMap.newKeySet();

    /**
     * {@code Block#getState(boolean useSnapshot)} ของ Paper/Folia หาไว้ครั้งเดียว —
     * {@code null} = เซิร์ฟเวอร์นี้ไม่มี (Spigot และ classpath ของเทสต์ซึ่งเป็น spigot-api 1.20.1)
     * ดูเหตุผลที่ {@link #stateOf(Block)}
     */
    private static final MethodHandle STATE_WITHOUT_SNAPSHOT = findStateWithoutSnapshot();

    /** {@code org.bukkit.block.Crafter} (1.20.3+) — {@code null} = เซิร์ฟเวอร์นี้ไม่มี crafter */
    private static final Class<?> CRAFTER_STATE = findClass("org.bukkit.block.Crafter");
    /** {@code Crafter#isSlotDisabled(int)} — อ่านว่าผู้เล่นปิดช่องไหนไว้ */
    private static final Method CRAFTER_SLOT_DISABLED = findMethod(CRAFTER_STATE, "isSlotDisabled", int.class);

    public ContainerAccess(PipeConfig config, ExternalStorageGuard storageGuard) {
        this.config = config;
        this.storageGuard = storageGuard;
    }

    /** inventory ที่ท่อใช้ได้ที่ตำแหน่งนี้ หรือ null ถ้าห้ามแตะ */
    public Inventory inventoryAt(Location loc) {
        return loc == null ? null : inventoryOf(loc.getBlock());
    }

    /** inventory ที่ท่อใช้ได้ของบล็อกนี้ หรือ null ถ้าห้ามแตะ */
    public Inventory inventoryOf(Block block) {
        Material type = block.getType();
        if (type.isAir() || !config.isContainerAllowed(type)) {
            return null;
        }

        Location loc = block.getLocation();
        // isEmpty() ก่อนเสมอ: บัญชีดำว่างในเซิร์ฟปกติ จะได้ไม่ต้องประกอบสตริง key ทุกครั้งที่แตะกล่อง
        if (!distrusted.isEmpty() && distrusted.contains(key(loc))) {
            return null; // เคยจับได้ว่าโกหกเรื่องจำนวนของ -> เลิกยุ่งถาวร
        }

        Container container;
        try {
            if (!(stateOf(block) instanceof Container state)) {
                return null;
            }
            container = state;
        } catch (Throwable t) {
            return null; // อ่าน BlockState ไม่ได้ (chunk/ปลั๊กอินอื่นแทรก) -> ไม่แตะ ปลอดภัยไว้ก่อน
        }

        // ของจริงไม่ได้อยู่ใน tile entity -> เขียนลงไปแล้วของหาย, ดูดออกมาแล้วอาจเสกของ
        if (storageGuard.isPluginManaged(loc)) {
            return null;
        }

        Inventory inventory;
        try {
            inventory = container.getInventory();
        } catch (Throwable t) {
            return null;
        }
        return storageGuard.isForeignInventory(inventory) ? null : inventory;
    }

    /**
     * BlockState ของบล็อกนี้ <b>โดยไม่ถ่ายสำเนา</b>เมื่อเซิร์ฟเวอร์ทำได้ (ต้องเรียกบน region ของบล็อก)
     *
     * <p>{@code Block#getState()} บน Spigot และ Paper คือ "snapshot": serialize tile entity ทั้งก้อนแล้ว
     * parse กลับ = ก๊อปของทุกชิ้นในกล่อง ท่อเรียกมันกับทุก output ทุก pulse (ค้นท่อตรวจปลายทางทุกตัวผ่าน
     * {@link #isUsable}) แล้วเรียกซ้ำอีกตอนย้ายของ — เครื่องคัดแยก 30 output จึงก๊อป chest เต็ม ๆ 30 ใบต่อ
     * pulse ทั้งที่ของไปลงใบเดียว Paper/Folia มี {@code getState(false)} ที่ไม่ก๊อปอะไรเลย และ
     * {@code Container#getInventory()} ห่อ tile entity ตัวจริงอยู่แล้วทั้งสองแบบ ผลจึงเหมือนกันทุกประการ
     *
     * <p>skill.md กำหนดว่าใช้ Bukkit API ล้วน — ตรงนี้ไม่ได้ฝ่ากฎนั้น: เป็น<b>ทางลัดเสริม</b>ผ่าน reflection
     * ที่มีทางสำรองให้ผลเหมือนกันทุกประการ (แบบเดียวกับ hook ของ WildChests) ถ้าเซิร์ฟเวอร์ไม่มีเมธอดนี้
     * (Spigot) หรือเรียกแล้วพัง ก็กลับไปใช้ {@code getState()} ตามเดิม
     */
    public static BlockState stateOf(Block block) {
        return stateOf(block, STATE_WITHOUT_SNAPSHOT);
    }

    /** แยกไว้ให้เทสต์ส่ง handle ของตัวเองเข้ามาได้ (classpath ของเทสต์ไม่มี getState(boolean)) */
    static BlockState stateOf(Block block, MethodHandle withoutSnapshot) {
        if (withoutSnapshot != null) {
            try {
                return (BlockState) withoutSnapshot.invokeExact(block, false);
            } catch (Throwable ignored) {
                // มีเมธอดแต่เรียกไม่สำเร็จ -> ทางเดิม (ผลเหมือนกัน แค่ช้ากว่า)
            }
        }
        return block.getState();
    }

    private static MethodHandle findStateWithoutSnapshot() {
        try {
            return MethodHandles.publicLookup().findVirtual(Block.class, "getState",
                    MethodType.methodType(BlockState.class, boolean.class));
        } catch (Throwable t) {
            return null; // Spigot: ไม่มี overload นี้ -> ใช้ getState() เสมอ
        }
    }

    private static Class<?> findClass(String name) {
        try {
            return Class.forName(name, false, ContainerAccess.class.getClassLoader());
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method findMethod(Class<?> owner, String name, Class<?>... params) {
        if (owner == null) {
            return null;
        }
        try {
            return owner.getMethod(name, params);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * จำนวน "ของจริง" ของไอเทมชนิดนี้ในกล่องที่ตำแหน่งนี้ — ตัวเลขที่ใช้ตรวจการอนุรักษ์ของ
     *
     * <p>ถาม<b>เจ้าของกล่อง</b>ก่อนเสมอ แล้วค่อยตกมานับจาก inventory เอง เพราะกล่องบางชนิด
     * (storage unit ของ WildChests) เก็บจำนวนจริงไว้ข้างนอก inventory แล้ววาดสต๊าคโชว์ค้างไว้
     * ในช่องเดิมตลอด — นับจาก inventory จะได้เลขเท่าเดิมทุกครั้งไม่ว่าของจะเข้าออกไปเท่าไหร่
     * ด่านตรวจการอนุรักษ์จึงฟ้องผิดทุกรอบ แล้วท่อจะขึ้นบัญชีดำกล่องที่จริง ๆ ทำงานถูกต้อง
     *
     * <p>คืนเป็น {@link BigInteger} เพราะ storage unit เก็บของได้เกิน {@code int} หลายเท่า
     * ผลต่างต้องคำนวณบนชนิดนี้ ไม่งั้น overflow แล้วกลายเป็น "นับไม่ตรง" ทั้งที่ตรง
     */
    public BigInteger trueCount(Location loc, Inventory inv, ItemStack proto) {
        BigInteger reported = storageGuard.reportedCount(loc, proto);
        return reported != null
                ? reported
                : BigInteger.valueOf(InventoryOps.countMatching(inv, proto));
    }

    /**
     * ปลายทางนี้รับไอเทมชนิดนี้ได้ไหม — กล่องธรรมดาตอบ true เสมอ
     *
     * <p>สองเคสที่ตอบ false:
     * <ol>
     *   <li><b>กล่อง shulker ที่จะโดนยัด shulker เข้าไปอีกใบ</b> — vanilla ห้ามไว้ผ่าน
     *       {@code canPlaceItem} แต่ {@link Inventory#addItem} <b>ไม่ได้เช็คกฎนั้นเลย</b>
     *       ท่อจึงซ้อน shulker ในตัวเองได้ทั้งที่ hopper ในเกมทำไม่ได้ = ช่องโหว่ที่ผู้เล่นใช้
     *       ทำ NBT ซ้อนกันจนบวมเพื่อถ่วง/ทำให้ไคลเอนต์ค้างได้ จึงกันไว้ตรงนี้
     *       (เทียบด้วยชื่อ Material ลงท้าย SHULKER_BOX เพื่อให้ครอบคลุมทั้ง 17 สีทุกเวอร์ชัน)</li>
     *   <li>กล่องที่รับได้ชนิดเดียว (storage unit) ซึ่งจะ<b>โยนของทิ้งลงพื้น</b>ถ้าใส่ผิดชนิด
     *       โดยที่ {@code addItem} ยังบอกว่ารับครบ ถ้าไม่ถามก่อน ด่านนับของฝั่งปลายทางจะขึ้นบัญชีดำ
     *       กล่องที่ทำงานถูกต้อง ดู {@link ExternalStorageGuard#rejectsType}</li>
     * </ol>
     */
    public boolean acceptsType(Location loc, Inventory inv, ItemStack proto) {
        if (inv != null && inv.getType() == InventoryType.SHULKER_BOX && isShulkerBox(proto)) {
            return false;
        }
        return !storageGuard.rejectsType(loc, proto);
    }

    /**
     * ปลายทางที่เป็นบล็อกชนิดนี้ รับไอเทมชนิดนี้ได้ไหม — ตัดสินจาก <b>Material อย่างเดียว</b>
     *
     * <p>มีคู่กับ {@link #acceptsType} เพราะเวอร์ชันนั้นต้องมี {@code Inventory} ของปลายทาง ซึ่งบน
     * Folia อ่านได้เฉพาะบน region ของมัน = รู้ตอนดูดของไม่ได้ ผลคือถ้ามี shulker หลงอยู่ในกล่อง
     * ต้นทางของท่อที่ปลายทางเป็น shulker ท่อจะเลือกชนิดนั้นทุกรอบ ดูดออกมาแล้วยัดไม่ลง คืนกลับ
     * วนแบบนี้ตลอดไป = ของชนิดอื่นไม่มีวันได้ไป (ผู้เล่นโยน shulker ใบเดียวลงกล่องก็ล็อกท่อคนอื่นได้)
     * Material ของกล่องปลายทางถูกอ่านไว้ตั้งแต่ตอนค้นท่อแล้ว จึงใช้คัดชนิดตั้งแต่ต้นทางได้เลย
     *
     * <p>เวอร์ชันนี้ไม่รู้ว่าท่อเข้ากล่องทางด้านไหน — ใช้ {@link #canHold(Material, BlockFace, ItemStack)}
     * เมื่อรู้ด้าน (กฎช่องของเตา/แท่นปรุงยาขึ้นกับด้าน)
     */
    public static boolean canHold(Material destBlock, ItemStack proto) {
        return canHold(destBlock, null, proto);
    }

    /**
     * เหมือน {@link #canHold(Material, ItemStack)} บวกกฎช่องที่ตัดสินได้จาก Material + ด้านที่ท่อเข้า
     * ({@code entryFace} = ด้านของกล่องที่ output piston ประกบ, {@link PipeOutput#entryFace()}):
     * เตาที่ท่อเข้าทางข้าง/ล่างรับแต่เชื้อเพลิง, แท่นปรุงยารับเฉพาะของที่ด้านนั้นมีช่องให้ลง
     * ({@link SlotRules#canEnter}) — คัดตั้งแต่ extract ด้วยเหตุผลเดียวกับกฎ shulker (ท่อไม่ตัน)
     * และใช้ได้กับ output ที่อยู่คนละ region บน Folia ด้วย; crafter ตัดสินจาก Material ไม่ได้ จึงปล่อยผ่าน
     */
    public static boolean canHold(Material destBlock, BlockFace entryFace, ItemStack proto) {
        if (isShulkerBox(destBlock) && isShulkerBox(proto)) {
            return false;
        }
        return SlotRules.canEnter(destBlock, entryFace, proto);
    }

    // ------------------------------------------------------------------
    // ปลายทางมีที่ว่างไหม + ใส่ของตามกฎช่อง
    // ------------------------------------------------------------------

    /**
     * ปลายทางนี้รับ proto ได้อย่างน้อย 1 ชิ้น "ตอนนี้" ไหม — <b>ต้องเรียกบน region ของ dest</b>
     *
     * <p>ใช้ตอนเลือกชนิดของที่จะดูด: ถ้าไม่ตัดปลายทางที่เต็มแล้วทิ้ง ชนิดแรกในกล่องต้นทางที่ปลายทางเต็ม
     * จะถูกดูดออก-ยัดไม่ลง-คืนกลับวนทุก pulse และของชนิดอื่นที่อยู่หลังมันไม่มีวันได้ไป
     * (เครื่องคัดแยกหยุดทั้งเครื่องเพราะกล่องปลายทางใบเดียวเต็ม)
     *
     * <ul>
     *   <li>ใช้ไม่ได้ (ห้ามแตะ / ขึ้นบัญชีดำ / ไม่ใช่กล่อง) หรือรับชนิดนี้ไม่ได้ ({@link #acceptsType}) → false</li>
     *   <li>เจ้าของกล่องรายงานจำนวนจริงเอง (storage unit ของ WildChests) → true เพราะ inventory ที่เห็น
     *       เป็นแค่ช่องโชว์ ไม่บอกอะไรเรื่องความจุเลย</li>
     *   <li>เตา / แท่นปรุงยา / crafter → ตามกฎช่องของด้านที่ท่อเข้า ({@link SlotRules})</li>
     *   <li>นอกนั้นเกณฑ์เดียวกับ {@code addItem}: มีช่องว่าง หรือกองชนิดเดียวกันที่ยังไม่เต็ม</li>
     * </ul>
     * อ่านแล้วพัง → true (ไม่รู้ = กลับไปทำแบบเดิม เฟส insert ยังรับมือได้เหมือนเคย)
     */
    public boolean hasRoomFor(Location dest, BlockFace entryFace, ItemStack proto) {
        Inventory inv;
        try {
            inv = inventoryAt(dest);
        } catch (RuntimeException e) {
            return true;
        }
        return hasRoomFor(dest, inv, entryFace, proto);
    }

    /**
     * เหมือนข้างบน แต่ใช้ inventory ที่อ่านไว้แล้ว ({@code null} = ใช้ไม่ได้) — ให้ผู้เรียกที่ถามหลายชนิดต่อ
     * pulse อ่านกล่องปลายทางแค่ครั้งเดียว (inventory ห่อ tile entity ตัวจริง จึงเห็นสภาพปัจจุบันเสมอ)
     */
    boolean hasRoomFor(Location dest, Inventory inv, BlockFace entryFace, ItemStack proto) {
        if (inv == null) {
            return false;
        }
        try {
            if (!acceptsType(dest, inv, proto)) {
                return false;
            }
            if (storageGuard.reportedCount(dest, proto) != null) {
                return true;
            }
            SlotRules.Layout layout = layoutOf(dest, inv);
            if (layout.slotted()) {
                return SlotRules.fits(layout, entryFace, proto, inv.getContents(),
                        InventoryOps.slotCap(inv, proto));
            }
            return InventoryOps.hasRoomFor(inv.getStorageContents(), proto);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /**
     * ยัด proto จำนวน amount ลงปลายทางที่ท่อเข้ามาทางด้าน entryFace — คืนจำนวนที่ "ยัดไม่ลง"
     *
     * <p>กล่องทั่วไปใช้ {@code addItem} เหมือนเดิม (หั่นกองด้วย {@link InventoryOps#stacksOf} ก่อน)
     * ส่วนเตา / แท่นปรุงยา / crafter ใส่เฉพาะช่องที่ hopper ใส่ได้ ({@link SlotRules#planInsert})
     * แล้ว setItem ทีละช่อง — addItem ไม่รู้จักหน้าที่ของช่องเลย (แร่ล้นลงช่องผลลัพธ์ / ยัดช่องที่ปิดของ crafter)
     *
     * <p>ต้องเรียกบน region ของปลายทาง; โยน exception ได้ — ผู้เรียกต้องวัดของที่เข้าไปจริงเอง
     */
    int insert(Location dest, Inventory inv, BlockFace entryFace, ItemStack proto, int amount) {
        SlotRules.Layout layout = layoutOf(dest, inv);
        if (!layout.slotted()) {
            int left = 0;
            for (ItemStack s : inv.addItem(InventoryOps.stacksOf(proto, amount)).values()) {
                left += s.getAmount();
            }
            return left;
        }
        int[] plan = SlotRules.planInsert(layout, entryFace, proto, amount, inv.getContents(),
                InventoryOps.slotCap(inv, proto));
        return amount - InventoryOps.addToSlots(inv, proto, plan);
    }

    /**
     * ผังช่องของกล่องนี้ — <b>ต้องเรียกบน region ของมัน</b>
     *
     * <p>ดูจาก {@code InventoryType} ก่อน (ตรงกับ tile entity จริง: ตรวจแล้วว่า Spigot 1.21.8 / Paper 26.3 ตอบ
     * FURNACE/SMOKER/BLAST_FURNACE/BREWING/CRAFTER ถูกทุกตัว) แล้วค่อยดูชนิดบล็อกเผื่อเซิร์ฟเวอร์รุ่นที่ไม่แยก
     * type ของ crafter; crafter ต้องอ่านช่องที่ผู้เล่นปิดไว้จาก BlockState ด้วย — อ่านไม่ได้ = รับอะไรไม่ได้เลย
     */
    SlotRules.Layout layoutOf(Location loc, Inventory inv) {
        SlotRules.Kind kind;
        try {
            kind = inv == null ? SlotRules.Kind.GENERIC : SlotRules.kindOf(inv.getType());
        } catch (RuntimeException e) {
            kind = SlotRules.Kind.GENERIC;
        }
        if (kind == SlotRules.Kind.FURNACE || kind == SlotRules.Kind.BREWING) {
            return SlotRules.Layout.of(kind);
        }
        Block block = blockAt(loc);
        if (kind == SlotRules.Kind.GENERIC && block != null) {
            kind = SlotRules.kindOf(typeOf(block));
        }
        if (kind != SlotRules.Kind.CRAFTER) {
            return SlotRules.Layout.of(kind);
        }
        return new SlotRules.Layout(kind, crafterDisabledSlots(block));
    }

    /**
     * ช่องที่ผู้เล่นปิดไว้ของ crafter ที่บล็อกนี้ ผ่าน {@code org.bukkit.block.Crafter#isSlotDisabled}
     * (1.20.3+ จึงต้องเรียกผ่าน reflection) — {@code null} = อ่านไม่ได้
     */
    static boolean[] crafterDisabledSlots(Block block) {
        if (block == null) {
            return null;
        }
        try {
            return disabledSlots(stateOf(block), CRAFTER_STATE, CRAFTER_SLOT_DISABLED);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * อ่านช่องที่ปิดทั้ง 9 ช่องจาก state ด้วยเมธอดที่ให้มา — {@code null} ถ้า state ไม่ใช่ crafter /
     * เมธอดไม่มี / ค่าที่ได้ไม่ใช่ boolean (ไม่เดา: เดาว่า "เปิด" แล้วยัดของลงไป vanilla จะเปิดช่องนั้นคืน)
     */
    static boolean[] disabledSlots(Object state, Class<?> crafterType, Method isSlotDisabled) {
        if (state == null || crafterType == null || isSlotDisabled == null || !crafterType.isInstance(state)) {
            return null;
        }
        boolean[] disabled = new boolean[SlotRules.CRAFTER_SLOTS];
        try {
            for (int slot = 0; slot < disabled.length; slot++) {
                if (!(isSlotDisabled.invoke(state, slot) instanceof Boolean off)) {
                    return null;
                }
                disabled[slot] = off;
            }
        } catch (Throwable t) {
            return null;
        }
        return disabled;
    }

    private static Block blockAt(Location loc) {
        try {
            return loc == null ? null : loc.getBlock();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Material typeOf(Block block) {
        try {
            return block.getType();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static boolean isShulkerBox(ItemStack item) {
        return item != null && isShulkerBox(item.getType());
    }

    static boolean isShulkerBox(Material material) {
        return material != null && material.name().endsWith("SHULKER_BOX");
    }

    /** ท่อใช้บล็อกนี้เป็นต้นทาง/ปลายทางได้ไหม */
    public boolean isUsable(Block block) {
        return inventoryOf(block) != null;
    }

    /**
     * ขึ้นบัญชีดำกล่องที่ตำแหน่งนี้ถาวร (จนกว่าจะรีสตาร์ต/reload)
     *
     * @return true ถ้าเพิ่งถูกขึ้นบัญชีดำครั้งแรก — ใช้เป็นตัวกันการเตือนซ้ำแบบ atomic
     *         (ท่อสองเส้นที่ใช้กล่องเดียวกันคนละ region ก็จะเตือนแค่ครั้งเดียว)
     */
    public boolean distrust(Location loc) {
        return loc != null && distrusted.add(key(loc));
    }

    /**
     * เหมือน {@link #distrust(Location)} แต่รู้ inventory ที่จับได้ว่านับไม่ตรงด้วย: double chest ใช้ inventory ก้อนเดียวกัน
     * ผ่านบล็อกสองก้อน ถ้าขึ้นบัญชีดำแค่ซีกที่ท่อแตะ ท่ออีกเส้นที่แตะอีกซีกจะเสียหายได้อีกรอบ ("รอบเดียวต่อกล่อง" ไม่จริง)
     * จึงขึ้นบัญชีดำทั้งสองซีก
     *
     * @return ผลของตำแหน่ง loc เท่านั้น (true = เพิ่งถูกขึ้นบัญชีดำครั้งแรก) ใช้กันการเตือนซ้ำเหมือนเดิม
     */
    public boolean distrust(Location loc, Inventory inv) {
        boolean first = distrust(loc);
        if (inv instanceof DoubleChestInventory chest) {
            for (Inventory half : new Inventory[]{chest.getLeftSide(), chest.getRightSide()}) {
                try {
                    distrust(half == null ? null : half.getLocation());
                } catch (RuntimeException ignored) {
                    // อ่านตำแหน่งซีกนั้นไม่ได้ -> ขึ้นบัญชีดำได้เท่าที่รู้
                }
            }
        }
        return first;
    }

    /** true = กล่องนี้ถูกขึ้นบัญชีดำแล้ว */
    public boolean isDistrusted(Location loc) {
        return loc != null && distrusted.contains(key(loc));
    }

    private static String key(Location loc) {
        World world = worldOf(loc);
        return (world == null ? "?" : world.getName()) + ':' + loc.getBlockX() + ',' + loc.getBlockY() + ','
                + loc.getBlockZ();
    }

    /**
     * โลกของตำแหน่งนี้ หรือ null ถ้าไม่มี/ถูก unload ไปแล้ว — {@link Location#getWorld()} ไม่คืน null เมื่อโลกถูก unload
     * แต่<b>โยน</b> {@code IllegalArgumentException("World unloaded")} เช็ค {@code == null} เฉย ๆ จึงไม่เคยทำงาน
     */
    public static World worldOf(Location loc) {
        if (loc == null) {
            return null;
        }
        try {
            return loc.getWorld();
        } catch (IllegalArgumentException unloaded) {
            return null;
        }
    }

    /** "world x,y,z" สำหรับข้อความ log — ใช้ได้แม้โลกถูก unload ไปแล้ว */
    public static String describe(Location loc) {
        World world = worldOf(loc);
        return (world == null ? "?" : world.getName()) + " " + loc.getBlockX() + "," + loc.getBlockY() + ","
                + loc.getBlockZ();
    }
}
