package com.peakkup.pipeplugin.listener;

import com.peakkup.pipeplugin.ContainerAccess;
import com.peakkup.pipeplugin.ItemTransferService;
import com.peakkup.pipeplugin.NetworkDiscovery;
import com.peakkup.pipeplugin.NetworkRegistry;
import com.peakkup.pipeplugin.PipeConfig;
import com.peakkup.pipeplugin.PipeLang;
import com.peakkup.pipeplugin.PipeNetwork;
import com.tcoded.folialib.FoliaLib;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * ตรวจจับ rising-edge ของ redstone ที่จ่ายเข้า sticky piston -> สั่งย้ายของ 1 รอบ
 * ใช้ BlockRedstoneEvent (ไม่ใช่ piston event) เพราะ piston ที่หันเข้า container
 * จะดันไม่ได้และไม่ยิง extend event
 *
 * <p>BlockRedstoneEvent ไม่ได้ยิงทุกครั้งที่ไฟเปลี่ยน: ทุบคันโยก/คบเพลิง/ปุ่มที่ติดอยู่ หรือวางบล็อกที่ให้ไฟ
 * เปลี่ยนไฟของ piston โดยไม่มีอีเวนต์นี้เลย จึงฟัง BlockBreakEvent / BlockPlaceEvent ด้วยเพื่อเช็คไฟใหม่ของ piston
 * ที่รู้จักอยู่แล้ว ไม่งั้นสถานะ "มีไฟ" ค้างแล้วกลืนขอบขาขึ้นครั้งถัดไป (กดแล้วไม่เกิดอะไร)
 */
public final class RedstoneTriggerListener implements Listener {

    private static final BlockFace[] NEIGHBOURS = {
            BlockFace.SELF, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST,
            BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
    };

    /** 6 ทิศหลัก — ใช้อ่านไฟที่เข้า piston ทีละด้าน */
    private static final BlockFace[] FACES = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST,
            BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
    };

    private final FoliaLib foliaLib;
    private final NetworkRegistry registry;
    private final NetworkDiscovery discovery;
    private final ItemTransferService transferService;
    private final PipeConfig config;
    private final PipeLang lang;
    private final Logger log;

    /** สถานะของ sticky piston หนึ่งตัว — รวมไว้ก้อนเดียวเพื่อค้น map ครั้งเดียวต่อ event */
    private static final class PistonState {
        /** มีงานเช็คไฟที่ queue ไว้แล้วและยังไม่ได้รัน */
        final AtomicBoolean queued = new AtomicBoolean();
        /**
         * ล็อก busy ประจำ input piston ตัวนี้ — ทุก PipeNetwork ที่ค้นจาก piston ตัวนี้ใช้ตัวเดียวกัน
         * (cache ของท่อถูกล้างได้ทุกเมื่อที่มีบล็อกเปลี่ยนข้างท่อ ถ้าล็อกอยู่กับ network ใน cache รอบที่ยังวิ่งค้าง
         * บน Folia จะไม่กันรอบใหม่อีกต่อไป)
         */
        final AtomicBoolean busy = new AtomicBoolean();
        /** powered ครั้งล่าสุดที่ตรวจ — ใช้จับขอบขาขึ้น */
        volatile boolean powered;
        /**
         * game tick ของโลก ({@link World#getGameTime}) ที่ท่อยิงรอบล่าสุด — ใช้บังคับ min-pulse-interval-ticks
         * นับเป็น tick จริงของเกม ไม่ใช่นาฬิกาเครื่อง: tick ไม่ได้ยาว 50 ms เสมอ (ไล่ tick หลังแลค / /tick sprint)
         * ถ้าเทียบเป็นมิลลิวินาที pulse ที่ห่างกันครบ N tick จะถูกตัดทิ้งทั้งที่ไม่ควร
         */
        volatile long lastFire;
        /** ยิงไปแล้วอย่างน้อยหนึ่งครั้ง (ไม่ใช้ lastFire = 0 เป็นค่า "ยังไม่เคยยิง" เพราะ tick 0 เป็นค่าที่ถูกต้อง) */
        volatile boolean fired;
        /** ปัญหาที่เตือนไปแล้วสำหรับท่อนี้ — เตือนครั้งเดียวต่อปัญหา ไม่สแปม console ทุก pulse */
        volatile NetworkDiscovery.Problem reported;

        PistonState(boolean powered) {
            this.powered = powered;
        }
    }

    private final Map<Location, PistonState> pistons = new ConcurrentHashMap<>();

    public RedstoneTriggerListener(FoliaLib foliaLib,
                                   NetworkRegistry registry,
                                   NetworkDiscovery discovery,
                                   ItemTransferService transferService,
                                   PipeConfig config,
                                   PipeLang lang,
                                   Logger log) {
        this.foliaLib = foliaLib;
        this.registry = registry;
        this.discovery = discovery;
        this.transferService = transferService;
        this.config = config;
        this.lang = lang;
        this.log = log;
    }

    @EventHandler(ignoreCancelled = true)
    public void onRedstone(BlockRedstoneEvent event) {
        scan(event.getBlock(), true);
    }

    /**
     * ทุบบล็อก: แหล่งไฟที่ถูกทุบตอนติดอยู่ (คันโยก/คบเพลิง/ปุ่ม/repeater) ไม่ยิง BlockRedstoneEvent เลย
     * — เช็คไฟใหม่ของ piston ที่รู้จักอยู่แล้วรอบ ๆ (และ piston ที่ถูกทุบเองจะถูกล้างสถานะทิ้งตอนเช็ค)
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!pistons.isEmpty()) {
            scan(event.getBlock(), false);
        }
    }

    /** วางบล็อก: บล็อกที่ให้ไฟ (redstone block / คบเพลิง) หรือบล็อกที่ตัดไฟ เปลี่ยนไฟของ piston ได้โดยไม่มีอีเวนต์ไฟ */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!pistons.isEmpty()) {
            scan(event.getBlock(), false);
        }
    }

    /**
     * หา sticky piston ที่ไฟอาจเพิ่งเปลี่ยนเพราะบล็อกนี้ — ติดกันโดยตรง หรือห่างไปหนึ่งบล็อกทึบ
     *
     * @param create true = สร้างสถานะให้ piston ที่ยังไม่เคยเห็นได้ (อีเวนต์ที่ยิง "ก่อน" ไฟเปลี่ยน จึงอ่านค่าตั้งต้นได้ถูก);
     *               false = แค่เช็คซ้ำ piston ที่มีสถานะอยู่แล้ว
     */
    private void scan(Block block, boolean create) {
        for (BlockFace face : NEIGHBOURS) {
            Block near = (face == BlockFace.SELF) ? block : block.getRelative(face);
            Material type = near.getType();
            if (type == Material.STICKY_PISTON) {
                consider(near, create);
                continue;
            }
            // ไฟที่มาถึง piston "ผ่านบล็อกทึบ": ปุ่ม/คันโยก/รีพีตเตอร์/dust ที่จ่ายเข้าบล็อกข้าง piston
            // แล้วบล็อกนั้นจ่ายต่อเข้า piston อีกทอด — event ยิงที่ตัวอุปกรณ์ซึ่งห่าง piston 2 บล็อก
            // เดิมเราดูแค่ระยะ 1 ท่อจึงไม่ตอบสนองเลยทั้งที่ piston มีไฟจริง (อาการ "กดแล้วไม่เกิดอะไร")
            // เคสนี้เจอบ่อยเมื่อติด filter เยอะ: หน้าของ piston ถูก item frame จองไว้ จนต้องย้ายปุ่มไปติดบล็อกข้าง ๆ
            // ดูต่อเฉพาะบล็อกทึบ (นำไฟได้) จึงไม่เพิ่มต้นทุนให้ redstone ทั่วไปที่อยู่กลางอากาศ/บนกระจก
            if (face != BlockFace.SELF && type.isOccluding()) {
                for (BlockFace f : NEIGHBOURS) {
                    if (f == BlockFace.SELF) {
                        continue;
                    }
                    Block candidate = near.getRelative(f);
                    if (candidate.getType() == Material.STICKY_PISTON) {
                        consider(candidate, create);
                    }
                }
            }
        }
    }

    /** sticky piston ตัวนี้อาจเพิ่งได้/เสียไฟ -> queue งานเช็คไฟ (ถ้ายังไม่ได้ queue ไว้) */
    private void consider(Block candidate, boolean create) {
        Location loc = candidate.getLocation();
        PistonState state = pistons.get(loc);
        if (state == null) {
            if (!create) {
                return;
            }
            // ตัวกรองราคาถูก: ข้าม sticky piston ที่ "ไม่มีทางเป็นท่อ" (ไม่ใช่ท่อที่ cache ไว้
            // และไม่มีกระจกติดอยู่เลย) เพื่อไม่ schedule งานทุกครั้งที่ redstone ขยับใกล้
            // sticky piston ธรรมดา (เช่น ประตู/กลไก redstone ทั่วไป) — piston ที่มีสถานะแล้วเช็คเสมอ
            // (ไม่งั้นไฟที่เปลี่ยนตอนกระจกถูกรื้อชั่วคราวจะไม่ถูกบันทึก แล้วกลืนขอบขาขึ้นครั้งต่อไป)
            if (registry.get(loc) == null && !hasAdjacentGlass(candidate)) {
                return;
            }
            // ค่าตั้งต้น = ไฟ ณ ตอนนี้ ซึ่งเป็นค่า "ก่อนเปลี่ยน" (อีเวนต์ไฟยิงก่อนค่าถูกเขียนลงโลก) — ถ้าเริ่มที่ false เสมอ
            // piston ที่มีไฟค้างอยู่แล้ว (คันโยกเปิดค้างตอนรีสตาร์ต) จะยิงรอบผีทันทีที่มี redstone อะไรขยับใกล้ ๆ
            state = pistons.computeIfAbsent(loc, k -> new PistonState(isPowered(candidate)));
        }
        // redstone หนึ่งครั้งยิง event ออกมาเป็นชุด (dust ทั้งเส้นอัปเดตทีละก้อน, ทั้งขาขึ้นและขาลง)
        // แต่ทุกก้อนถามคำถามเดียวกันคือ "ตอนงานรัน piston ตัวนี้มีไฟหรือยัง" ซึ่งอ่านสดตอนนั้นอยู่แล้ว
        // จึง queue ไว้ตัวเดียวพอ — กันคลื่นงานที่เช็คไฟซ้ำ ๆ ทั้งที่ได้คำตอบเดียวกัน
        if (!state.queued.compareAndSet(false, true)) {
            return;
        }
        // เช็คกำลังไฟจริงบนเธรดของ region ที่เป็นเจ้าของ (tick ถัดไป, Folia-safe)
        // จงใจไม่รันทันที: ตอน event นี้ยิง ค่ากำลังไฟของบล็อกยังไม่ถูกเขียนลงโลก
        PistonState queuedState = state;
        try {
            foliaLib.getScheduler().runAtLocation(loc, t -> checkPiston(loc, queuedState));
        } catch (RuntimeException | Error e) {
            state.queued.set(false); // schedule ไม่ติด -> อย่าล็อกไว้จนท่อตายถาวร
            throw e;
        }
    }

    /** มีกระจก (ชนิดที่ใช้ทำท่อ) ติด sticky piston นี้อยู่ไหม — เช็คเร็ว ไม่ต้องสร้าง BlockState */
    private static boolean hasAdjacentGlass(Block piston) {
        for (BlockFace f : NEIGHBOURS) {
            if (f == BlockFace.SELF) {
                continue;
            }
            if (NetworkDiscovery.isPipeGlass(piston.getRelative(f).getType())) {
                return true;
            }
        }
        return false;
    }

    /**
     * piston ตัวนี้ "มีไฟ" แบบ piston ใน vanilla ไหม: ไฟเข้าทางด้านไหนก็ได้<b>ยกเว้นด้านหัว</b>
     * ({@code PistonBaseBlock#getNeighborSignal} ข้ามทิศที่ตัวเองหัน)
     *
     * <p>หัวของ input piston ประกบกล่องต้นทางเสมอ ถ้านับไฟด้านนั้นด้วย: เปิด trapped chest ที่เป็นต้นทาง (CraftBukkit ยิง
     * BlockRedstoneEvent ตอนมีคนเปิด) = ท่อดูดของออกจากกล่องที่ผู้เล่นกำลังเปิดอยู่ และตราบใดที่ต้นทางยังมีไฟ
     * (เปิดค้าง / barrel ที่มีคันโยกติด) ไฟของท่อเองจะถูกกลืนหมดเพราะสถานะค้างเป็น "มีไฟ"
     *
     * <p>{@code neighbour.isBlockFacePowered(f)} = {@code hasSignal(neighbourPos, f)} ของ vanilla ตรงตัว (ตรวจจาก
     * CraftBlock ของ Spigot แล้ว) ไม่รวม quasi-connectivity เหมือนเดิม
     */
    static boolean isPowered(Block piston) {
        BlockFace facing = NetworkDiscovery.facingOf(piston);
        if (facing == null) {
            return piston.isBlockIndirectlyPowered();
        }
        for (BlockFace f : FACES) {
            if (f != facing && piston.getRelative(f).isBlockFacePowered(f)) {
                return true;
            }
        }
        return false;
    }

    private void checkPiston(Location loc, PistonState state) {
        state.queued.set(false); // ปลดก่อนอ่านค่า: event ที่มาทีหลังต้อง queue รอบใหม่ได้

        Block piston = loc.getBlock();
        if (piston.getType() != Material.STICKY_PISTON) {
            pistons.remove(loc, state); // ไม่ใช่ piston แล้ว -> ทิ้งสถานะ ไม่ให้ map บวมสะสม / piston ใหม่ไม่รับของเก่า
            return;
        }

        boolean powered = isPowered(piston);
        boolean was = state.powered;
        state.powered = powered;

        if (!powered || was) {
            return; // ไม่ใช่ขอบขาขึ้น
        }

        // rate limit: กัน clock เร็ว ๆ ยิงรัว (นับต่อท่อ ต่อ input piston เป็น game tick)
        int interval = config.minPulseIntervalTicks();
        if (interval > 0) {
            long now = gameTime(piston);
            if (state.fired && now - state.lastFire < interval) {
                return;
            }
            state.lastFire = now;
            state.fired = true;
        }

        // กล่องต้นทางว่าง = รอบนี้ไม่มีอะไรให้ย้ายแน่ ๆ -> ไม่สแกน item frame/ไม่ดูดของให้เปลือง
        // (ท่อที่ต่อ clock ไว้แล้วกล่องว่างยิงมาแบบนี้ทุก pulse) — แต่ถ้ายังไม่มีท่อนี้ใน cache (หลังรีสตาร์ต /
        // ถูกล้างเพราะมีบล็อกเปลี่ยนข้าง ๆ) ค้นครั้งเดียวให้ PistonGuard รู้จักบล็อกของท่ออีกครั้ง และให้คำเตือน
        // เรื่องท่อเสียออกได้ ไม่งั้นท่อที่ต้นทางว่างจะไม่ถูก cache เลย แล้ว piston ข้างนอกดันกระจกของมันได้
        if (discovery.sourceIsEmpty(piston)) {
            if (registry.get(loc) == null && state.reported == null) {
                refresh(loc, state, piston);
            }
            return;
        }

        // ขอบขาขึ้น -> ค้นท่อ "ใหม่ทุกรอบ" แล้วย้ายของ 1 รอบ
        //
        // จงใจไม่เชื่อ cache ในการตัดสินโทโพโลยี เพราะการเปลี่ยนบล็อกหลายแบบไม่ยิง event ให้ invalidate
        // (WorldEdit / /fill / ปลั๊กอินอื่น) และบางลำดับการวางก็ไม่โดน invalidate ด้วย เช่น
        // "วาง output piston ก่อน แล้วค่อยวางกล่องปลายทาง" — ตอนวางกล่อง เพื่อนบ้านของมันคือ piston
        // ซึ่งยังไม่เคยถูก track (ตอนนั้นยังไม่ใช่ output) จึงไม่มีอะไรถูก invalidate → output ใหม่
        // "ล่องหน" จนกว่าจะไปทุบบล็อกอื่นให้ cache ล้าง
        //
        // BFS ถูกจำกัดด้วย max-pipe-length อยู่แล้ว (~64 บล็อก) + มี rate limit ต่อท่อ จึงถูกพอที่จะทำทุก pulse
        // cache ยังมีอยู่เพื่อ: กันการรื้อ reverse index ทุกรอบ (ถ้าโทโพโลยีเท่าเดิม) และให้ PistonGuard ใช้
        PipeNetwork net = refresh(loc, state, piston);
        if (net != null) {
            transferService.transfer(net);
        }
    }

    /**
     * ค้นท่อใหม่แล้วอัปเดต cache + คำเตือน — คืน network ที่ใช้ย้ายของ (null = ไม่ใช่ท่อที่ใช้ได้)
     * ทุก network ของ piston ตัวนี้ใช้ล็อก busy ตัวเดียวกันของ {@link PistonState} (รอบเก่าที่ยังวิ่งอยู่ต้องกันรอบใหม่ได้
     * แม้ cache จะเพิ่งถูกล้างไป)
     */
    private PipeNetwork refresh(Location loc, PistonState state, Block piston) {
        NetworkDiscovery.Result found = discovery.discover(piston);
        PipeNetwork fresh = found.network();
        if (fresh == null) {
            registry.remove(loc);
            report(loc, state, found);
            return null;
        }
        state.reported = null; // ท่อกลับมาใช้ได้ -> ถ้าพังอีกให้เตือนใหม่

        PipeNetwork cached = registry.get(loc);
        if (cached != null && cached.sameTopologyAs(fresh)) {
            return cached; // เหมือนเดิมทุกอย่าง -> ใช้ตัวเดิม (คงล็อก busy, ไม่ต้องแตะ index)
        }
        fresh.useLock(state.busy);
        registry.put(fresh);
        return fresh;
    }

    /** game tick ปัจจุบันของโลกที่ piston อยู่ (นับขึ้นทีละ 1 ทุก tick ไม่ถูก /time set แก้) */
    private static long gameTime(Block piston) {
        World world = piston.getWorld();
        return world == null ? 0L : world.getGameTime();
    }

    /**
     * แจ้งแอดมินว่าทำไมท่อที่ "หน้าตาเป็นท่อ" ถึงไม่ทำงาน — ครั้งเดียวต่อปัญหาต่อท่อ
     * เดิมทุกกรณีเงียบหมด ผู้เล่นเห็นแค่ว่ากดแล้วไม่เกิดอะไร โดยไม่มีเบาะแสให้ไล่เลย
     */
    private void report(Location loc, PistonState state, NetworkDiscovery.Result found) {
        NetworkDiscovery.Problem problem = found.problem();
        if (problem == NetworkDiscovery.Problem.NONE) {
            state.reported = null;
            return;
        }
        if (problem == state.reported) {
            return;
        }
        state.reported = problem;
        String key = switch (problem) {
            case TOO_LONG -> "discovery.too-long";
            case TOO_LARGE -> "discovery.too-large";
            case MIXED_COLOURS -> "discovery.mixed-colours";
            default -> null;
        };
        if (key != null) {
            log.warning(lang.msg(key, "loc", ContainerAccess.describe(loc), "value", found.detail()));
        }
    }
}
