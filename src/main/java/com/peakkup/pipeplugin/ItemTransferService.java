package com.peakkup.pipeplugin;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * ย้ายของต่อ 1 pulse:
 *   1) extract (region ต้นทาง): เลือก "ชนิดเดียว" ต่อรอบ (ชนิดแรกตามลำดับช่องที่มี output รับได้จริงตอนนี้)
 *      ดูดสูงสุด items-per-cycle ชิ้น; ของที่ stack ไม่ได้ (maxStackSize<=1) ดูดได้แค่ 1 ชิ้น/รอบ
 *   2) distribute: route ชนิดนั้นด้วย {@link PipeRouter} แล้วเติม output ตามลำดับ (priority fill)
 *      การใส่ของแต่ละ output ทำบน region ของ output นั้น (Folia-safe) ต่อกันด้วย CompletableFuture
 *   3) return (region ต้นทาง): ของที่เหลือ (ทุก output เต็ม) คืนต้นทาง ถ้าต้นทางเต็มอีกก็ drop กันของหาย
 *
 * <p>เตา / แท่นปรุงยา / crafter ใส่และดูดเฉพาะช่องที่ hopper ใน vanilla ใช้ได้ ({@link SlotRules})
 */
public final class ItemTransferService {

    private final RegionExecutor regions;
    private final PipeConfig config;
    private final PipeRouter router;
    private final PipeLang lang;
    private final ContainerAccess containers;
    /** logger ของปลั๊กอิน (มี prefix [PipePlugin]) — Logger.getLogger("PipePlugin") เฉย ๆ บน Spigot ไม่มีชื่อปลั๊กอินกำกับ */
    private final Logger log;

    /**
     * งานที่ของยังอยู่ในมือ (ดูดออกมาแล้ว ยังคืน/ส่งไม่จบ) — บน Folia ถ้าปลั๊กอินถูกปิดระหว่างรอบที่พาดข้าม region
     * งานที่ schedule ค้างไว้จะไม่ถูกรันอีกเลย ของในมือจึงหายแบบไม่มีใครรู้ PipePlugin#onDisable ใช้ชุดนี้บอกแอดมินว่าหายไปกี่ชิ้น
     */
    private final Set<TypeJob> inFlight = ConcurrentHashMap.newKeySet();

    public ItemTransferService(RegionExecutor regions, PipeConfig config, PipeRouter router,
                               PipeLang lang, ContainerAccess containers) {
        this(regions, config, router, lang, containers, Logger.getLogger("PipePlugin"));
    }

    public ItemTransferService(RegionExecutor regions, PipeConfig config, PipeRouter router,
                               PipeLang lang, ContainerAccess containers, Logger log) {
        this.regions = regions;
        this.config = config;
        this.router = router;
        this.lang = lang;
        this.containers = containers;
        this.log = log;
    }

    /** งานย้ายของหนึ่งชนิดต่อหนึ่งรอบ */
    private static final class TypeJob {
        final ItemStack proto;          // ตัวแทนของชนิดนี้ (amount = 1)
        final List<PipeOutput> outputs; // ปลายทางเรียงตามลำดับความสำคัญ (ตัดตัวที่รับไม่ได้แน่ ๆ ออกแล้ว)
        final List<int[]> sourceSlots;  // ช่องต้นทางที่ดูดมา {slot, amount} — ใช้คืนกลับที่เดิม
        final Inventory sourceInventory; // ใช้ประกอบ InventoryMoveItemEvent เท่านั้น (อาจเป็น null)
        final int taken;                // ดูดออกมาทั้งหมดกี่ชิ้น — เทียบกับ remaining ตอนคืนของ = ส่งถึงจริงไหม
        /** output ที่ปลั๊กอินอื่นอนุญาตไปแล้วตอนเลือกชนิด — ตอนใส่จึงไม่ต้องยิง InventoryMoveItemEvent ซ้ำ */
        final Set<PipeOutput> approved;
        int remaining;                  // ยังเหลือต้องส่งอีกกี่ชิ้น

        TypeJob(ItemStack proto, int taken, List<PipeOutput> outputs, List<int[]> sourceSlots,
                Inventory sourceInventory, Set<PipeOutput> approved) {
            this.proto = proto;
            this.taken = taken;
            this.remaining = taken;
            this.outputs = outputs;
            this.sourceSlots = sourceSlots;
            this.sourceInventory = sourceInventory;
            this.approved = approved;
        }
    }

    /**
     * ของที่ยังค้างอยู่ในมือของรอบที่ยังไม่จบ (ชิ้น) — เรียกตอนปิดปลั๊กอิน: บน Bukkit/Paper ทุกรอบจบใน tick เดียวจึงเป็น 0
     * เสมอ บน Folia คือของของรอบที่พาดข้าม region ที่ scheduler จะไม่รันต่อแล้ว (หาย)
     */
    public int itemsInFlight() {
        int n = 0;
        for (TypeJob job : inFlight) {
            n += Math.max(0, job.remaining);
        }
        return n;
    }

    public void transfer(PipeNetwork net) {
        if (!net.tryAcquire()) {
            return;
        }
        // การ acquire สำเร็จแล้ว: ต่อจากนี้ "ทุก" ทางออกต้อง release ไม่งั้นท่อค้างถาวร
        //  1) สแกน item frame แบบ region-safe ก่อน (buildAsync) -> ได้ FrameIndex
        //  2) extract บน region ต้นทาง -> distribute -> whenComplete(release)
        // ทุก path ที่พัง (schedule ไม่ติด / future จบแบบ exception) ต้อง release
        try {
            FrameIndex.buildAsync(regions, net, lang, log).whenComplete((frames, err) -> {
                if (err != null || frames == null) {
                    net.release();
                    log.log(Level.WARNING, lang.msg("transfer.frame-scan-failed"), err);
                    return;
                }
                try {
                    regions.at(net.sourceContainer(), () -> extractAndDistribute(net, frames))
                            .exceptionally(e -> {
                                // task body ไม่เคยรันสำเร็จ (extractAndDistribute จัดการ release เองไม่ได้)
                                net.release();
                                log.log(Level.WARNING, lang.msg("transfer.extract-task-failed"), e);
                                return null;
                            });
                } catch (RuntimeException | Error e) {
                    net.release();
                    log.log(Level.WARNING, lang.msg("transfer.schedule-failed"), e);
                }
            });
        } catch (RuntimeException | Error e) {
            net.release();
            log.log(Level.WARNING, lang.msg("transfer.schedule-failed"), e);
        }
    }

    // --- เฟส 1: ดูดของ + เตรียมเส้นทาง (บน region ต้นทาง) ---
    private void extractAndDistribute(PipeNetwork net, FrameIndex frames) {
        List<TypeJob> jobs;
        try {
            jobs = extract(net, frames);
        } catch (RuntimeException | Error e) {
            // อะไรก็ตามที่พังในเฟสดูด (เช่น world unload) ต้องปลด busy ไม่งั้นท่อจะค้างถาวร
            // ของที่ดูดออกมาแล้วถูกคืนไปก่อนที่ exception จะหลุดมาถึงตรงนี้ (ดู removeUpTo / extract)
            net.release();
            log.log(Level.WARNING, lang.msg("transfer.extract-phase-failed"), e);
            return;
        }
        inFlight.addAll(jobs);
        distribute(net, jobs);
    }

    private List<TypeJob> extract(PipeNetwork net, FrameIndex frames) {
        Inventory source = inventoryAt(net.sourceContainer());
        if (source == null) {
            return Collections.emptyList();
        }

        // เตา/แท่นปรุงยา: ดูดได้เฉพาะช่องที่ hopper ใต้กล่องดูดได้ (เตา = ช่องผลลัพธ์) ไม่งั้นของดิบที่รอเผา
        // จะถูกดึงออกไปก่อนผลลัพธ์; กล่องทั่วไปและ crafter = ทุกช่องตามลำดับเหมือนเดิม
        SlotRules.Kind kind = containers.layoutOf(net.sourceContainer(), source).kind();
        ItemStack[] contents = source.getContents();
        int[] order = SlotRules.extractOrder(kind);
        int candidates = order == null ? contents.length : order.length;

        // inventory ของปลายทางที่อ่านได้บนเธรดนี้ อ่านครั้งเดียวต่อ pulse ไม่ว่าจะถามกี่ชนิด
        // (เครื่องคัดแยกที่ปลายทางเต็มหลายใบจะถามซ้ำทุกชนิดในกล่องต้นทาง)
        Map<Location, Inventory> destInventories = new HashMap<>();

        // 1 รอบ = 1 ชนิดเท่านั้น: เลือกชนิดแรก (ตามลำดับช่อง) ที่มี output รับได้จริง
        // (ถ้าชนิดแรกไปไม่ได้เพราะโดน filter/ไม่มีปลายทาง/ปลายทางเต็ม จะข้ามไปลองชนิดถัดไป เพื่อไม่ให้ท่อตัน)
        List<ItemStack> seen = new ArrayList<>();
        for (int k = 0; k < candidates; k++) {
            int slot = order == null ? k : order[k];
            if (slot < 0 || slot >= contents.length) {
                continue;
            }
            ItemStack stack = contents[slot];
            if (stack == null || stack.getType() == Material.AIR || stack.getAmount() <= 0) {
                continue;
            }
            if (!SlotRules.canExtract(kind, slot, stack)) {
                continue; // ช่องนี้ดูดของชิ้นนี้ไม่ได้ (เช่นถ่านในช่องเชื้อเพลิงของเตา)
            }
            if (alreadySeen(seen, stack)) {
                continue;
            }
            seen.add(stack.clone());

            ItemStack proto = stack.clone();
            proto.setAmount(1);

            List<PipeOutput> outputs = outputsFor(net, proto, frames, destInventories);
            if (outputs.isEmpty()) {
                continue; // ชนิดนี้ไปไหนไม่ได้ตอนนี้ -> ลองชนิดถัดไป
            }

            // เพดานต่อรอบ: ปกติ items-per-cycle; แต่ของที่ stack ไม่ได้ (maxStackSize<=1) ส่งได้แค่ 1 ชิ้น
            int cap = proto.getMaxStackSize() <= 1 ? 1 : config.itemsPerCycle();

            // ถามปลั๊กอินป้องกัน/กรองของ "ก่อนดูด" (เหมือน hopper ที่ถามก่อนย้ายจริง): output ที่ถูกปฏิเสธถูกตัดทิ้ง
            // ถ้าไม่เหลือเลยก็ข้ามไปชนิดถัดไปเหมือนปลายทางเต็ม — เดิมรู้ผลหลังดูดออกมาแล้ว ชนิดที่ถูกปฏิเสธทุก output
            // จึงถูกเลือก-ดูด-ยกเลิก-คืนวนทุก pulse และของชนิดอื่นที่อยู่หลังมันไม่มีวันได้ไป
            Set<PipeOutput> approved = new HashSet<>();
            int planned = Math.min(cap, InventoryOps.countMatching(source, proto));
            outputs = allowedNow(net, source, proto, planned, outputs, destInventories, approved);
            if (outputs.isEmpty()) {
                continue;
            }

            BigInteger before = containers.trueCount(net.sourceContainer(), source, proto);
            // removeUpTo คืนของที่ดูดไปแล้วกลับช่องเดิมเองถ้าพังกลางทาง
            InventoryOps.Taken taken =
                    InventoryOps.removeUpTo(source, proto, cap, SlotRules.removableSlots(kind, proto));
            if (taken.total() <= 0) {
                continue;
            }

            // --- ด่านกันของหาย/ของเพิ่มที่ต้นทาง: ต้นทางต้องเสียของไปเท่าที่เราดูดมาจริง ๆ ---
            // อ่านซ้ำในเธรดเดิม tick เดียวกัน จึงไม่มีใครมาแทรกกลางคัน ผลต่างที่ได้คือความจริง
            // "จำนวนจริง" มาจาก trueCount ซึ่งถามเจ้าของกล่องก่อน (storage unit นับจาก inventory ไม่ได้)
            // ถ้ายังไม่ตรง แปลว่ากล่องนี้ไม่มีใครรู้จัก และเราแยกไม่ออกเลยว่าเป็นแบบไหน:
            //   ก) "ไอเทมโชว์" — ของไม่เคยหายไปจริง  -> ส่งต่อ = เสกของ (dupe)
            //   ข) "หักจริงแต่วาดกลับ" — ปลั๊กอินหักจำนวนจริงไปแล้วแต่วาดสต๊ากเดิมคืน -> ทิ้ง = ของหาย
            // เราถือของอยู่ในมือ ณ จุดนี้ จึงต้อง "ยัดกลับทั้งหมด" เสมอ — ห้ามทิ้งเด็ดขาด
            // แล้วขึ้นบัญชีดำกล่องนี้ถาวร ความเสียหายจึงถูกจำกัดไว้ที่รอบเดียวต่อกล่อง ไม่ใช่ทุก pulse
            BigInteger removed;
            try {
                removed = before.subtract(containers.trueCount(net.sourceContainer(), source, proto));
            } catch (RuntimeException | Error e) {
                // นับซ้ำไม่ได้ แต่ของถูกดูดออกมาอยู่ในมือแล้ว: ต้องคืนก่อนทิ้งรอบนี้ ไม่งั้นหายไปพร้อม exception
                returnLeftovers(net, Collections.singletonList(new TypeJob(proto, taken.total(),
                        Collections.emptyList(), taken.slots(), source, Collections.emptySet())));
                throw e;
            }
            if (!removed.equals(BigInteger.valueOf(taken.total()))) {
                returnLeftovers(net, Collections.singletonList(new TypeJob(proto, taken.total(),
                        Collections.emptyList(), taken.slots(), source, Collections.emptySet())));
                if (containers.distrust(net.sourceContainer(), source)) {
                    log.warning(lang.msg("transfer.source-not-conserved",
                            "loc", describe(net.sourceContainer()),
                            "inv", source.getClass().getSimpleName(),
                            "took", String.valueOf(taken.total()),
                            "lost", removed.toString()));
                }
                return Collections.emptyList();
            }

            // ได้ชนิดที่จะส่งแล้ว -> คืน job เดียว แล้วหยุด (ไม่ส่งชนิดอื่นในรอบนี้)
            // เอฟเฟกต์ที่ต้นทางย้ายไปเล่นตอนคืนของ — เมื่อรู้แล้วว่ามีของถึงปลายทางจริง (ดู returnLeftovers)
            return Collections.singletonList(
                    new TypeJob(proto, taken.total(), outputs, taken.slots(), source, approved));
        }
        return Collections.emptyList();
    }

    /**
     * output ที่ปลั๊กอินอื่น (ป้องกันพื้นที่ / กรองของของ hopper) ยอมให้ของชนิดนี้ไปถึง — ถามตอนเลือกชนิด ก่อนดูดของจริง
     * ด้วยจำนวนที่ตั้งใจจะย้าย ตัวที่ผ่านถูกจดไว้ใน {@code approved} เพื่อไม่ยิงอีเวนต์ซ้ำตอนใส่
     *
     * <p>ถามได้เฉพาะปลายทางที่เธรดนี้อ่านกล่องได้ (Bukkit/Paper = ทุกตัว, Folia = region เดียวกับต้นทาง)
     * ปลายทางคนละ region ยังถูกถามตอนใส่ตามเดิม ({@link #allowedByListeners})
     */
    private List<PipeOutput> allowedNow(PipeNetwork net, Inventory source, ItemStack proto, int amount,
                                        List<PipeOutput> outputs, Map<Location, Inventory> destInventories,
                                        Set<PipeOutput> approved) {
        if (!config.callInventoryMoveEvent() || source == null) {
            return outputs;
        }
        List<PipeOutput> allowed = new ArrayList<>(outputs.size());
        for (PipeOutput out : outputs) {
            Location dest = out.destContainer();
            Inventory inv = null;
            if (regions.ownsCurrentThread(dest)) {
                try {
                    if (destInventories.containsKey(dest)) {
                        inv = destInventories.get(dest);
                    } else {
                        inv = inventoryAt(dest);
                        destInventories.put(dest, inv);
                    }
                } catch (RuntimeException ex) {
                    inv = null; // อ่านไม่ได้ -> ให้ตอนใส่ตัดสินเหมือนเดิม
                }
            }
            if (inv == null) {
                allowed.add(out);
                continue;
            }
            if (callMoveEvents(source, proto, amount, inv)) {
                approved.add(out);
                allowed.add(out);
            }
        }
        return allowed;
    }

    /**
     * output ที่ของชนิดนี้ไปได้ "จริงตอนนี้" เรียงตามลำดับความสำคัญเดิมของ {@link PipeRouter} — ตัดสองแบบ:
     * <ol>
     *   <li>รับชนิดนี้ไม่ได้แน่ ๆ จาก Material ที่จำไว้ตอนค้นท่อ + ด้านที่ท่อเข้า (shulker ซ้อน shulker /
     *       ช่องของเตา-แท่นปรุงยา) — ไม่ต้องแตะ region อื่นจึงใช้ได้กับทุก output (§4.1f)</li>
     *   <li>ปลายทางที่อ่านได้บนเธรดนี้และไม่มีที่ให้แม้ชิ้นเดียว — เดิมเลือกชนิดแรกที่มีปลายทาง "รับชนิดได้"
     *       โดยไม่ดูว่าเต็มไหม: ชนิดที่กล่องปลายทางเต็มถูกดูดออก-ยัดไม่ลง-คืนกลับทุก pulse และของชนิดอื่น
     *       ที่อยู่หลังมันไม่มีวันได้ไป (เครื่องคัดแยกหยุดทั้งเครื่องเพราะกล่องเดียวเต็ม)</li>
     * </ol>
     * output ที่ถูกตัดจะไม่ถูกลองในเฟส insert ด้วย (ไม่ยิง InventoryMoveItemEvent ให้มัน)
     * ปลายทางบน region อื่น (Folia) อ่านจากที่นี่ไม่ได้ → ไม่รู้ → คงไว้ให้เฟส insert ตัดสินเหมือนเดิม
     */
    private List<PipeOutput> outputsFor(PipeNetwork net, ItemStack proto, FrameIndex frames,
                                        Map<Location, Inventory> destInventories) {
        List<PipeOutput> route = router.route(net, proto, frames);
        List<PipeOutput> usable = new ArrayList<>(route.size());
        for (PipeOutput out : route) {
            if (!ContainerAccess.canHold(out.destMaterial(), out.entryFace(), proto)) {
                continue;
            }
            if (certainlyNoRoom(out, proto, destInventories)) {
                continue;
            }
            usable.add(out);
        }
        return usable;
    }

    /**
     * true = ยืนยันได้ว่าปลายทางนี้รับชนิดนี้ไม่ได้เลยตอนนี้ — "ยืนยันได้" เฉพาะกล่องที่เธรดนี้อ่านได้
     * ({@code ownsCurrentThread}: เสมอบน Bukkit/Paper, region เดียวกันบน Folia) อ่านแล้วพัง = ไม่รู้ = false
     */
    private boolean certainlyNoRoom(PipeOutput out, ItemStack proto, Map<Location, Inventory> destInventories) {
        Location dest = out.destContainer();
        if (!regions.ownsCurrentThread(dest)) {
            return false;
        }
        try {
            Inventory inv;
            if (destInventories.containsKey(dest)) {
                inv = destInventories.get(dest);
            } else {
                inv = inventoryAt(dest);
                destInventories.put(dest, inv);
            }
            return !containers.hasRoomFor(dest, inv, out.entryFace(), proto);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    // --- เฟส 2: เติมของลง output ตามลำดับ (chain ข้าม region) ---
    private void distribute(PipeNetwork net, List<TypeJob> jobs) {
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (TypeJob job : jobs) {
            for (PipeOutput out : job.outputs) {
                chain = chain.thenCompose(v -> {
                    if (job.remaining <= 0) {
                        return CompletableFuture.completedFuture(null);
                    }
                    return regions.at(out.destContainer(), () -> insertStep(net, job, out));
                });
            }
        }
        // handle(): กลืน exception จาก insert ทุกขั้น เพื่อ "การันตี" ว่าเฟสคืนของยังทำงานเสมอ
        // (ถ้าปล่อยให้ exception ลามผ่าน thenCompose เฟสคืนของจะถูกข้าม = ของที่ดูดมาแล้วหาย)
        chain.handle((v, e) -> {
                    if (e != null) {
                        log.log(Level.WARNING, lang.msg("transfer.insert-phase-error"), e);
                    }
                    return null;
                })
                .thenCompose(v -> regions.at(net.sourceContainer(), () -> returnLeftovers(net, jobs)))
                .whenComplete((v, e) -> {
                    net.release();
                    if (e != null) {
                        // เฟสคืนของ schedule ไม่ติดเลย (world unload ฯลฯ) = ของที่ยังค้างในมือไม่มีที่ไป
                        // เคสสุดขอบเดียวที่ของหายได้ ต้องไม่เงียบ ให้แอดมินเห็นว่าหายไปกี่ชิ้น
                        int stranded = 0;
                        for (TypeJob job : jobs) {
                            stranded += Math.max(0, job.remaining);
                        }
                        log.log(Level.WARNING, lang.msg("transfer.return-schedule-failed",
                                "loc", describe(net.sourceContainer()),
                                "count", String.valueOf(stranded)), e);
                    }
                    jobs.forEach(inFlight::remove);
                });
    }

    private void insertStep(PipeNetwork net, TypeJob job, PipeOutput out) {
        Location dest = out.destContainer();
        Inventory inv;
        BigInteger before;
        try {
            inv = inventoryAt(dest);
            if (inv == null || job.remaining <= 0) {
                return;
            }
            // ปลายทางรับชนิดนี้ไม่ได้ (shulker ซ้อน shulker / storage unit ที่เก็บของคนละชนิด)
            // -> ข้ามไป output ถัดไป ถ้ายัดไปของจะตกพื้นหรือกล่องที่ทำงานถูกต้องจะโดนขึ้นบัญชีดำ
            if (!containers.acceptsType(dest, inv, job.proto)) {
                return;
            }
            // ให้ปลั๊กอินป้องกันพื้นที่/บันทึกประวัติได้เห็นและยับยั้งได้ ก่อนที่ของจะขยับจริง
            if (!allowedByListeners(net, job, out, inv)) {
                return;
            }
            before = containers.trueCount(dest, inv, job.proto);
        } catch (RuntimeException ex) {
            // ยังไม่ได้แตะปลายทางเลย -> ของยังอยู่ในมือครบ เฟสคืนของจะส่งกลับต้นทาง
            log.log(Level.WARNING, lang.msg("transfer.insert-failed"), ex);
            return;
        }

        int sent = job.remaining;
        int inserted;
        try {
            // กล่องทั่วไป = addItem (หั่นกองตาม maxStackSize ก่อน); เตา / แท่นปรุงยา / crafter = ใส่เฉพาะช่องที่
            // hopper ใส่ได้ผ่านด้านที่ output piston ประกบ — ดู ContainerAccess#insert
            int left = containers.insert(dest, inv, out.entryFace(), job.proto, sent);
            inserted = sent - left;
        } catch (RuntimeException ex) {
            // ใส่พังกลางคัน: อาจใส่ลงไปได้บางส่วนแล้ว จึงต้อง "วัดของจริง" เอา
            // ถ้าเดามั่ว ๆ ว่าไม่เข้าเลยแล้วคืนต้นทางทั้งก้อน จะกลายเป็น dupe เท่าที่เข้าไปแล้ว
            log.log(Level.WARNING, lang.msg("transfer.insert-failed"), ex);
            int gained = gainOf(dest, inv, job.proto, before, sent);
            if (gained < 0) {
                // ใส่พังแล้วนับซ้ำก็ไม่ได้: ไม่มีทางรู้ว่าเข้าไปเท่าไหร่ — คืนต้นทางทั้งหมด (ของไม่หาย) แต่ขึ้นบัญชีดำกล่องนี้
                // ทันที ถ้ามันเก็บไปบางส่วนจริง ความเสียหายจะจบที่รอบเดียว ไม่ใช่ dupe ซ้ำทุก pulse
                gained = 0;
                if (containers.distrust(dest, inv)) {
                    log.warning(lang.msg("transfer.dest-unverifiable",
                            "loc", describe(dest),
                            "inv", inv.getClass().getSimpleName()));
                }
            }
            job.remaining = sent - gained;
            return;
        }

        // --- ด่านฝั่งปลายทาง: กล่องต้องได้ของเพิ่มเท่าที่การใส่ (addItem / setItem รายช่อง) บอกว่ารับไป ---
        // ไม่สมมาตรกับฝั่งต้นทางโดยตั้งใจ: ตรงนี้ของ "ออกจากมือเราไปแล้ว" ถ้าเดาว่ามันไม่ได้เก็บ
        // แล้วดึงกลับไปคืนต้นทาง แต่จริง ๆ มันเก็บไว้ = dupe ทันที จึงได้แค่ตรวจจับ + ขึ้นบัญชีดำ
        // ไม่พยายามกู้ของรอบนี้ ผลคือแย่ที่สุด = เสียหายรอบเดียวต่อกล่อง แล้วไม่แตะมันอีกเลย
        // ด้วยเหตุผลเดียวกัน ถ้ากล่อง "เก็บจริงมากกว่าที่บอก" ส่วนเกินนั้นห้ามคืนต้นทาง (มันอยู่ในกล่องแล้ว)
        int gained = gainOf(dest, inv, job.proto, before, sent);
        job.remaining = sent - Math.max(inserted, gained);
        if (gained != inserted && containers.distrust(dest, inv)) {
            log.warning(lang.msg("transfer.dest-not-conserved",
                    "loc", describe(dest),
                    "inv", inv.getClass().getSimpleName(),
                    "sent", String.valueOf(inserted),
                    "gained", gained < 0 ? "?" : String.valueOf(gained)));
        }

        if (sent > job.remaining) {
            // มีของเข้าปลายทางจริง -> เอฟเฟกต์ที่ปลายทาง (เราอยู่บน region ปลายทางอยู่แล้ว)
            playEffect(dest);
        }
    }

    /**
     * ยิง {@link InventoryMoveItemEvent} ให้ปลั๊กอินอื่นตัดสินก่อนย้ายของจริง — false = ถูกยกเลิก
     *
     * <p>นี่คือทางเดียวที่ปลั๊กอินป้องกันพื้นที่ (WorldGuard / GriefPrevention / Towny / LWC)
     * และปลั๊กอินบันทึกประวัติ (CoreProtect) จะ "เห็น" การขนของของท่อได้ ถ้าไม่ยิง ผู้เล่นจะเอา
     * sticky piston ไปจ่อกล่องในเขตของคนอื่นแล้วดูดของออกมาได้เลย โดยไม่มีอะไรขวางและไม่มีล็อก
     * — ช่องโหว่แบบเดียวกับ hopper ลอดเข้าเขต ซึ่งเซิร์ฟทั่วไปกันไว้ผ่านอีเวนต์นี้อยู่แล้ว
     *
     * <p>ส่วนใหญ่ถูกถามไปแล้วตั้งแต่ตอนเลือกชนิด ({@link #allowedNow}) — ตรงนี้เหลือเฉพาะ output ที่ตอนนั้นอ่านกล่องไม่ได้
     * (คนละ region บน Folia) เพื่อไม่ยิงซ้ำกับ output ที่อนุญาตไปแล้ว
     *
     * <p><b>Folia:</b> ยิงเฉพาะเมื่อกล่องต้นทางอยู่ใน region เดียวกับที่เรากำลังรันอยู่ เพราะ listener
     * ของคนอื่นอาจไปอ่าน {@code event.getSource()} ซึ่งเป็น inventory ของอีก region = ผิดกฎเธรดของ
     * Folia ท่อข้าม region จริง ๆ จึงข้ามการยิงอีเวนต์ไป (ระบุไว้ใน config.yml)
     */
    private boolean allowedByListeners(PipeNetwork net, TypeJob job, PipeOutput out, Inventory dest) {
        Inventory source = job.sourceInventory;
        if (!config.callInventoryMoveEvent() || source == null || job.approved.contains(out)) {
            return true;
        }
        if (!regions.ownsCurrentThread(net.sourceContainer())) {
            return true;
        }
        return callMoveEvents(source, job.proto, job.remaining, dest);
    }

    /**
     * ยิง {@link InventoryMoveItemEvent} <b>สองครั้ง</b> — false = ครั้งใดครั้งหนึ่งถูกยกเลิก
     *
     * <p>ยิงด้วยจำนวนทั้งก้อน (ไม่ใช่ทีละชิ้น) — ปลั๊กอินป้องกันดูตำแหน่งต้นทาง/ปลายทางเป็นหลัก ไม่ได้ดูจำนวน
     *
     * <p>ปลั๊กอินป้องกันตัดสินจาก initiator ว่าต้องตรวจฝั่งไหน และตรวจแค่ฝั่งที่<b>ไม่ใช่</b> initiator: WorldGuard ตรวจ
     * source เมื่อ initiator ไม่ใช่ source และตรวจ target โดยใช้ initiator เป็นต้นเหตุ (ถ้า initiator คือ target เอง = ผ่านเสมอ),
     * LWC ตรวจ destination เมื่อ initiator คือ source ไม่งั้นตรวจ source — อีเวนต์เดียวจึงปิดได้แค่ทางเดียว:
     * <ul>
     *   <li>initiator = ปลายทาง ({@code false}, แบบ hopper ที่ดูดของจากกล่องข้างบน) — ตรวจฝั่งต้นทาง
     *       กัน "เอา sticky piston ไปจ่อกล่องในเขตคนอื่นแล้วดูดของออก"</li>
     *   <li>initiator = ต้นทาง ({@code true}, แบบ hopper ที่ดันของเข้ากล่อง) — ตรวจฝั่งปลายทาง
     *       กัน "เอา output piston ไปจ่อกล่องที่ล็อกไว้แล้วยัดของเข้าไป" (เดิมยิงแค่แบบแรก ทางนี้จึงเปิดโล่ง)</li>
     * </ul>
     * ท่อเป็นทั้งตัวดูดและตัวดัน จึงต้องผ่านทั้งสองแบบ เหมือน hopper ในตำแหน่งเดียวกัน
     */
    private boolean callMoveEvents(Inventory source, ItemStack proto, int amount, Inventory dest) {
        try {
            for (boolean sourceInitiated : new boolean[]{false, true}) {
                ItemStack moved = proto.clone();
                moved.setAmount(Math.max(1, amount));
                InventoryMoveItemEvent event = new InventoryMoveItemEvent(source, moved, dest, sourceInitiated);
                Bukkit.getPluginManager().callEvent(event);
                if (event.isCancelled()) {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            // อีเวนต์พัง (listener ของคนอื่นโยน exception / API ต่างเวอร์ชัน) -> ปล่อยผ่าน
            // ห้ามให้ของค้างในมือเพราะปลั๊กอินอื่นพัง
            log.log(Level.WARNING, lang.msg("transfer.move-event-failed"), t);
            return true;
        }
    }

    /** ของชนิดนี้ในกล่องเพิ่มขึ้นจริงกี่ชิ้น (บีบให้อยู่ในช่วง 0..sent) — -1 = นับไม่ได้ (ผู้เรียกต้องตัดสินเอง) */
    private int gainOf(Location loc, Inventory inv, ItemStack proto, BigInteger before, int sent) {
        try {
            BigInteger gained = containers.trueCount(loc, inv, proto).subtract(before);
            if (gained.signum() <= 0) {
                return 0;
            }
            // storage unit เก็บได้เกิน int -> เทียบบน BigInteger ก่อนค่อยแปลง ไม่งั้น overflow
            return gained.compareTo(BigInteger.valueOf(sent)) >= 0 ? sent : gained.intValue();
        } catch (RuntimeException ex) {
            return -1;
        }
    }

    // --- เฟส 3: คืนของที่เหลือกลับต้นทาง ---
    private void returnLeftovers(PipeNetwork net, List<TypeJob> jobs) {
        // มีของถึงปลายทางจริงอย่างน้อยหนึ่งชิ้นไหม — ต้องดูก่อนคืนของ (การคืนของแก้ remaining)
        // เดิมเอฟเฟกต์ที่ต้นทางเล่นทันทีหลังดูด: ปลายทางเต็มแล้วจ่ายไฟค้าง ต้นทางจึงมีเสียง/particle ทุก pulse
        // ทั้งที่ของแค่ถูกดูดออกแล้วคืนกลับ ผู้เล่นแยกไม่ออกว่าท่อทำงานหรือตัน
        // (งานที่สร้างตอนยกเลิกรอบในเฟสดูดมี taken == remaining เสมอ จึงไม่มีเอฟเฟกต์โดยธรรมชาติ)
        boolean delivered = false;
        for (TypeJob job : jobs) {
            if (job.remaining < job.taken) {
                delivered = true;
                break;
            }
        }
        try {
            putBack(net, jobs);
        } catch (RuntimeException ex) {
            // job.remaining ถูกล้างเป็น 0 ก็ต่อเมื่อของได้ที่ไปจริงแล้ว ที่เหลือจึงเป็นของที่ค้างในมือตอนพัง (อย่างมาก)
            int stranded = 0;
            for (TypeJob job : jobs) {
                stranded += Math.max(0, job.remaining);
            }
            log.log(Level.WARNING, lang.msg("transfer.return-failed",
                    "loc", describe(net.sourceContainer()),
                    "count", String.valueOf(stranded)), ex);
        }
        if (delivered) {
            playEffect(net.sourceContainer()); // อยู่บน region ต้นทางอยู่แล้ว
        }
    }

    private void putBack(PipeNetwork net, List<TypeJob> jobs) {
        Location sourceLoc = net.sourceContainer();
        Inventory source = inventoryAt(sourceLoc);
        SlotRules.Layout layout = source == null
                ? SlotRules.Layout.GENERIC
                : containers.layoutOf(sourceLoc, source);

        // 1) คืนเข้า "ช่องเดิม" ที่ดูดออกมาก่อน — ถ้าปลายทางเต็มสนิท ผังกล่องต้นทางจะเหมือนเดิมเป๊ะ
        //    (ไม่งั้น addItem จะยัดลงช่องแรกที่ว่าง = ของค่อย ๆ ถูกยุบมารวมช่องต้น ๆ ทุก pulse)
        //    crafter: ข้ามช่องที่ผู้เล่นเพิ่งปิดระหว่างรอบ (setItem ของ vanilla จะเปิดช่องนั้นคืน)
        //    แท่นปรุงยา: ข้ามช่องขวดที่มีของแล้ว (ช่องละชิ้นเดียว — คืนทับ/เติมเพิ่มไม่ได้)
        if (source != null) {
            boolean[] skip = null;
            if (layout.kind() == SlotRules.Kind.CRAFTER) {
                skip = layout.disabled();
            } else if (layout.kind() == SlotRules.Kind.BREWING) {
                skip = occupiedBottleSlots(source);
            }
            for (TypeJob job : jobs) {
                job.remaining = InventoryOps.restoreToOriginalSlots(
                        source, job.proto, job.remaining, job.sourceSlots, skip);
            }
        }

        // 2) ส่วนที่คืนช่องเดิมไม่ได้ (ถูกยึดไประหว่างรอบ) -> ยัดที่อื่นในต้นทาง
        //    ล้าง remaining หลังของได้ที่ไปแล้วเท่านั้น: ถ้าพังกลางทาง returnLeftovers จะบอกได้ว่าค้างกี่ชิ้น
        if (source != null && layout.slotted()) {
            // เตา / แท่นปรุงยา / crafter: addItem ยัดลงช่องไหนก็ได้ (ผลลัพธ์กลับเข้าช่องวัตถุดิบจนเตาตัน,
            // ยาลงช่องวัตถุดิบ, ช่องที่ปิดของ crafter ถูกเปิด) -> ใช้เฉพาะช่องที่ของ "กลับเข้าได้ถูกกฎ"
            // ที่เหลือ drop ที่ต้นทางเหมือนกรณีกล่องเต็ม
            for (TypeJob job : jobs) {
                if (job.remaining <= 0) {
                    continue;
                }
                int[] plan = SlotRules.planReturn(layout, job.proto, job.remaining, source.getContents(),
                        InventoryOps.slotCap(source, job.proto));
                job.remaining -= InventoryOps.addToSlots(source, job.proto, plan);
                if (job.remaining > 0) {
                    dropItems(sourceLoc, Arrays.asList(InventoryOps.stacksOf(job.proto, job.remaining)));
                }
                job.remaining = 0;
            }
            return;
        }

        List<ItemStack> toReturn = new ArrayList<>();
        for (TypeJob job : jobs) {
            if (job.remaining > 0) {
                Collections.addAll(toReturn, InventoryOps.stacksOf(job.proto, job.remaining));
            }
        }
        if (toReturn.isEmpty()) {
            return;
        }

        if (source != null) {
            Map<Integer, ItemStack> still = source.addItem(toReturn.toArray(new ItemStack[0]));
            if (!still.isEmpty()) {
                dropItems(sourceLoc, still.values());
            }
        } else {
            dropItems(sourceLoc, toReturn);
        }
        for (TypeJob job : jobs) {
            job.remaining = 0;
        }
    }

    /** ช่องขวด (0-2) ของแท่นปรุงยาที่มีของอยู่แล้ว — vanilla ให้ช่องละชิ้นเดียว จึงห้ามคืนของทับหรือเติมเพิ่ม */
    private static boolean[] occupiedBottleSlots(Inventory stand) {
        boolean[] occupied = new boolean[3];
        int size = stand.getSize();
        for (int slot = 0; slot < occupied.length && slot < size; slot++) {
            ItemStack s = stand.getItem(slot);
            occupied[slot] = s != null && s.getType() != Material.AIR && s.getAmount() > 0;
        }
        return occupied;
    }

    private static String describe(Location loc) {
        return ContainerAccess.describe(loc);
    }

    /**
     * เคยลองชนิดนี้ไปแล้วในรอบนี้ไหม — เทียบเป๊ะเสมอ ({@code isSimilar}) ห้ามใช้โหมดของ filter
     * เพราะชนิดที่ถูกจัดว่า "เหมือนกัน" จะถูกดูดรวมกันแล้วสร้างใหม่จาก proto ตัวเดียว (ดู {@link InventoryOps})
     */
    private static boolean alreadySeen(List<ItemStack> seen, ItemStack stack) {
        for (ItemStack s : seen) {
            if (s.isSimilar(stack)) {
                return true;
            }
        }
        return false;
    }

    /**
     * เสียง + particle เล็ก ๆ ตอนย้ายของสำเร็จ (ให้ผู้เล่นแยกออกว่าท่อทำงาน ไม่ใช่พัง)
     * ต้องเรียกบน region ของ loc เท่านั้น (Folia). ห่อ Throwable ไว้ทั้งก้อน (รวมการอ่าน world) เพราะชื่อ
     * Particle/Sound อาจต่างข้ามเวอร์ชัน และเมธอดนี้ถูกเรียกในเฟสคืนของ — เอฟเฟกต์พังห้ามทำให้การย้ายของพัง/ของหาย
     */
    private void playEffect(Location loc) {
        if (!config.effectsEnabled()) {
            return;
        }
        try {
            World world = loc.getWorld();
            if (world == null) {
                return;
            }
            Location at = loc.clone().add(0.5, 1.0, 0.5);
            world.spawnParticle(Particle.CRIT, at, 6, 0.2, 0.2, 0.2, 0.0);
            world.playSound(loc, Sound.BLOCK_DISPENSER_DISPENSE, 0.4f, 1.4f);
        } catch (Throwable ignored) {
            // เอฟเฟกต์เป็นของประดับ; ข้ามไปเงียบ ๆ ถ้า API ต่างเวอร์ชัน
        }
    }

    private void dropItems(Location loc, Iterable<ItemStack> items) {
        World world = ContainerAccess.worldOf(loc);
        if (world == null) {
            // world ถูก unload -> ทิ้งไม่ได้ ต้องโยนให้ returnLeftovers เตือนพร้อมจำนวนที่ค้าง (เงียบ = ของหายโดยไม่มีใครรู้)
            throw new IllegalStateException("World unloaded at " + describe(loc));
        }
        Location drop = loc.clone().add(0.5, 1.0, 0.5);
        for (ItemStack item : items) {
            if (item != null && item.getType() != Material.AIR && item.getAmount() > 0) {
                world.dropItemNaturally(drop, item);
            }
        }
    }

    private Inventory inventoryAt(Location loc) {
        return containers.inventoryAt(loc);
    }
}
