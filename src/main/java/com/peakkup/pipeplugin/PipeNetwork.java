package com.peakkup.pipeplugin;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * โมเดลของท่อหนึ่งเส้น (input เดียว, ท่อสีเดียว, output ได้หลายจุด)
 *
 * เก็บเฉพาะ "โทโพโลยี" (กระจก + รายการ output) เพราะ filter (item frame) อ่านสดตอนย้ายของ
 * ทุก Location เก็บแบบ block location (จาก Block#getLocation) เพื่อใช้เป็น key ได้สม่ำเสมอ
 */
public final class PipeNetwork {

    private final Location inputPiston;
    private final Location sourceContainer;
    private final Material glassMaterial;
    private final Set<Location> pipeBlocks;
    private final List<PipeOutput> outputs;
    /** กระจก -> output ที่เกาะกระจกก้อนนั้น (อาจมีหลายตัวต่อก้อน) */
    private final Map<Location, List<PipeOutput>> outputsByGlass;

    /**
     * กันไม่ให้รอบการย้ายของซ้อนกัน (pulse รัว) — thread-safe สำหรับ Folia
     *
     * ไม่ final เพราะเราค้นท่อใหม่ทุก pulse: ถ้าโทโพโลยีเปลี่ยน object ใหม่ต้อง "รับช่วง" ล็อกตัวเดิม
     * ({@link #adoptLockFrom}) ไม่งั้นรอบเก่าที่ยังวิ่งอยู่จะซ้อนกับรอบใหม่ที่เห็นล็อกว่าง
     */
    private volatile AtomicBoolean busy = new AtomicBoolean(false);

    /**
     * แคชสิ่งที่คำนวณจากโทโพโลยีล้วน ๆ (จึงไม่มีวันเก่า ตราบใดที่ object นี้ยังถูกใช้อยู่)
     *
     * ทำแบบ lazy เพราะเราสร้าง PipeNetwork ใหม่ทุก pulse เพื่อเทียบโทโพโลยี แล้วทิ้งตัวใหม่
     * ถ้าเหมือนเดิม — คำนวณตอนสร้างจึงเสียเปล่าทุกรอบ ส่วนตัวที่ถูกใช้จริง (ตัวที่อยู่ใน cache)
     * จะคำนวณครั้งเดียวแล้วใช้ยาว
     */
    private volatile Set<Location> gateBlocks;
    private volatile int[][] frameChunks;
    private volatile RouteGraph routeGraph;

    public PipeNetwork(Location inputPiston,
                       Location sourceContainer,
                       Material glassMaterial,
                       Set<Location> pipeBlocks,
                       List<PipeOutput> outputs,
                       Map<Location, List<PipeOutput>> outputsByGlass) {
        this.inputPiston = inputPiston;
        this.sourceContainer = sourceContainer;
        this.glassMaterial = glassMaterial;
        this.pipeBlocks = pipeBlocks;
        this.outputs = outputs;
        this.outputsByGlass = outputsByGlass;
    }

    public Location inputPiston() {
        return inputPiston;
    }

    public Location sourceContainer() {
        return sourceContainer;
    }

    public Material glassMaterial() {
        return glassMaterial;
    }

    public Set<Location> pipeBlocks() {
        return pipeBlocks;
    }

    public List<PipeOutput> outputs() {
        return outputs;
    }

    public List<PipeOutput> outputsAtGlass(Location glass) {
        return outputsByGlass.getOrDefault(glass, Collections.emptyList());
    }

    /** บล็อกที่ item frame แปะแล้วมีผลเป็น gate: input piston + กระจกทุกก้อน + output piston ทุกตัว */
    public Set<Location> gateBlocks() {
        Set<Location> cached = gateBlocks;
        if (cached == null) {
            cached = new HashSet<>(pipeBlocks);
            cached.add(inputPiston);
            for (PipeOutput out : outputs) {
                cached.add(out.piston());
            }
            gateBlocks = cached;
        }
        return cached;
    }

    /**
     * chunk ที่ต้องสแกนหา item frame — chunk ของ gate block เอง + เพื่อนบ้านแนวนอน 4 ทิศ
     * (frame เกาะผิวนอก = อยู่ในบล็อกอากาศที่ติดกัน ซึ่งอาจข้าม chunk ที่ขอบพอดี
     * ส่วนแนวดิ่งอยู่คอลัมน์เดียวกันจึงไม่ต้องเพิ่ม) คืนคู่ {cx, cz} ที่ไม่ซ้ำกัน
     */
    public int[][] frameChunks() {
        int[][] cached = frameChunks;
        if (cached == null) {
            Map<Long, int[]> chunks = new LinkedHashMap<>();
            for (Location b : gateBlocks()) {
                int bx = b.getBlockX();
                int bz = b.getBlockZ();
                addChunk(chunks, bx, bz);
                addChunk(chunks, bx - 1, bz);
                addChunk(chunks, bx + 1, bz);
                addChunk(chunks, bx, bz - 1);
                addChunk(chunks, bx, bz + 1);
            }
            cached = chunks.values().toArray(new int[0][]);
            frameChunks = cached;
        }
        return cached;
    }

    private static void addChunk(Map<Long, int[]> chunks, int blockX, int blockZ) {
        int cx = blockX >> 4;
        int cz = blockZ >> 4;
        chunks.putIfAbsent(((long) cx << 32) ^ (cz & 0xffffffffL), new int[]{cx, cz});
    }

    /**
     * โทโพโลยีของท่อในรูปเลข index ให้ {@link PipeRouter} เดิน — สร้างครั้งแรกที่ถูกขอแล้วแคชไว้ (ดู {@link RouteGraph})
     *
     * <p>สร้างให้เสร็จทั้งก้อนก่อนค่อย publish ผ่าน volatile เหมือน {@link #gateBlocks()}: ถ้าสอง region thread
     * สร้างพร้อมกันบน Folia ก็ได้ของที่เท่ากันทุกประการ ใครเขียนทีหลังก็ไม่ผิด (benign race)
     */
    RouteGraph routeGraph() {
        RouteGraph cached = routeGraph;
        if (cached == null) {
            cached = new RouteGraph(this);
            routeGraph = cached;
        }
        return cached;
    }

    /**
     * ท่อในรูป "กราฟเลข index" สำหรับ {@link PipeRouter}: กระจกแต่ละก้อนได้เลข 0..n-1, ทิศได้เลขตาม
     * {@link Directions#FACES} แล้วเก็บว่าก้อนไหนติดก้อนไหน / output ไหนเกาะด้านไหน ไว้ในอาร์เรย์ int
     *
     * <p>ทำไมต้องมี: extract เรียก route ทีละชนิดไอเทมในกล่องต้นทาง และ sorter ที่ปลายทางเต็มจะ route
     * ทุกชนิดทุก pulse (สูงสุด 10 pulse/วิ ต่อท่อ) — แบบเดิมทุกก้อนกระจกของทุกชนิดต้องสร้าง Block + Location
     * ใหม่ แล้ว hash Location (UUID ของโลก + double) ใน pipeBlocks / visited / FrameIndex ซ้ำ ทั้งที่คำตอบ
     * "ก้อนไหนติดก้อนไหน" ไม่เปลี่ยนเลยตราบใดที่โทโพโลยีเดิม (object นี้ถูกใช้ซ้ำข้าม pulse ตราบที่
     * {@link PipeNetwork#sameTopologyAs} ยังจริง) จึงคำนวณครั้งเดียว แล้วต่อชนิดเหลือแค่อ่านอาร์เรย์
     *
     * <p><b>ความเท่ากับรุ่นเดิม:</b> key ทุกตัว (เพื่อนบ้าน / ตำแหน่ง piston / key ของ gate) สร้างแบบเดียวกับ
     * {@code Block#getRelative(f).getLocation()} ที่ router รุ่นเดิมได้ = block location ในโลกของ input piston
     * แล้วเทียบด้วย {@code Location#equals} / {@code PipeOutput#equals} เหมือนเดิมทุกจุด ผลจึงเหมือนเดิมเป๊ะ
     * (ล็อกไว้ด้วย PipeRouterEquivalenceTest) ข้อต่างเดียวคือทิศของ input piston อ่านจาก
     * {@code sourceContainer − inputPiston} แทนการอ่าน block data สด — discover ตั้ง
     * {@code source = piston.getRelative(facing)} และถูกเรียกใหม่ทุก pulse ก่อนย้ายของ จึงตรงกันเสมอ
     * (ถ้า piston หันไปทางอื่น ต้นทางย่อมเปลี่ยน = คนละโทโพโลยี = คนละ object)
     *
     * <p>immutable หลังสร้างเสร็จ → อ่านพร้อมกันจากหลาย region thread ได้ (Folia)
     */
    static final class RouteGraph {
        /** กระจกตามเลข index (ตัวเดียวกับใน pipeBlocks) — FrameIndex ใช้เป็น key หา gate ของกระจกแต่ละก้อน */
        final Location[] glass;
        /** neighbour[g * 6 + f] = เลขกระจกที่ติดกระจก g ทางทิศ f หรือ -1 (ไม่ใช่กระจกของท่อนี้) */
        final int[] neighbour;
        /** ทิศที่ input piston หันเข้ากล่องต้นทาง (เลขทิศ) หรือ -1 ถ้าต้นทางไม่ได้อยู่ติดกันแบบ 6 ทิศ */
        final int inputFacing;
        /** start[f] = เลขกระจกที่ติด input piston ทางทิศ f หรือ -1 */
        final int[] start;
        /** block location ของ input piston — key ของ gate บน input piston */
        final Location inputBlock;
        /**
         * output ที่ piston อยู่ติดกระจก g ทางทิศ f = ช่วง [outStart[g*6+f], outStart[g*6+f+1]) ของ
         * {@link #outAt}/{@link #outId} — ภายในทิศเดียวกันเรียงตาม {@link PipeNetwork#outputsAtGlass} เหมือนเดิม
         */
        final int[] outStart;
        final PipeOutput[] outAt;
        /**
         * เลขของ output ในช่องนั้น — output ที่ equals กันได้เลขเดียวกัน (piston ตัวเดียวถูกแขวนไว้ใต้
         * กระจกทุกก้อนที่มันติด) ใช้กันซ้ำแทน {@code List#contains} และเป็น index ของ gate ของ output
         */
        final int[] outId;
        /** block location ของ piston ตามเลข output — key ของ gate บน output piston */
        final Location[] outPiston;

        RouteGraph(PipeNetwork net) {
            BlockFace[] faces = Directions.FACES;
            // key ทุกตัวต้องอยู่ในโลกของ input piston เหมือน Block ที่ router รุ่นเดิมเดินไปถึงด้วย getRelative
            World world = net.inputPiston.getWorld();

            glass = net.pipeBlocks.toArray(new Location[0]);
            int n = glass.length;
            Map<Location, Integer> indexOf = new HashMap<>(n * 2);
            for (int g = 0; g < n; g++) {
                indexOf.put(glass[g], g);
            }

            neighbour = new int[n * 6];
            for (int g = 0; g < n; g++) {
                for (int f = 0; f < 6; f++) {
                    neighbour[g * 6 + f] = indexOf.getOrDefault(relative(world, glass[g], faces[f]), -1);
                }
            }

            int dx = net.sourceContainer.getBlockX() - net.inputPiston.getBlockX();
            int dy = net.sourceContainer.getBlockY() - net.inputPiston.getBlockY();
            int dz = net.sourceContainer.getBlockZ() - net.inputPiston.getBlockZ();
            int facing = -1;
            for (int f = 0; f < 6; f++) {
                if (faces[f].getModX() == dx && faces[f].getModY() == dy && faces[f].getModZ() == dz) {
                    facing = f;
                }
            }
            inputFacing = facing;

            inputBlock = new Location(world, net.inputPiston.getBlockX(),
                    net.inputPiston.getBlockY(), net.inputPiston.getBlockZ());
            start = new int[6];
            for (int f = 0; f < 6; f++) {
                start[f] = indexOf.getOrDefault(relative(world, inputBlock, faces[f]), -1);
            }

            // output ของกระจกแต่ละก้อนแยกตามด้านที่ piston อยู่ (เทียบตำแหน่ง piston แบบเดียวกับรุ่นเดิม)
            outStart = new int[n * 6 + 1];
            List<PipeOutput> at = new ArrayList<>();
            List<Integer> ids = new ArrayList<>();
            Map<PipeOutput, Integer> idOf = new HashMap<>();
            List<Location> pistons = new ArrayList<>();
            for (int g = 0; g < n; g++) {
                List<PipeOutput> here = net.outputsAtGlass(glass[g]);
                for (int f = 0; f < 6; f++) {
                    outStart[g * 6 + f] = at.size();
                    if (here.isEmpty()) {
                        continue;
                    }
                    Location pistonLoc = relative(world, glass[g], faces[f]);
                    for (PipeOutput out : here) {
                        if (!out.piston().equals(pistonLoc)) {
                            continue;
                        }
                        Integer id = idOf.get(out);
                        if (id == null) {
                            id = idOf.size();
                            idOf.put(out, id);
                            pistons.add(pistonLoc);
                        }
                        at.add(out);
                        ids.add(id);
                    }
                }
            }
            outStart[n * 6] = at.size();
            outAt = at.toArray(new PipeOutput[0]);
            outId = new int[ids.size()];
            for (int e = 0; e < outId.length; e++) {
                outId[e] = ids.get(e);
            }
            outPiston = pistons.toArray(new Location[0]);
        }

        /** block location ที่ติด base ทางทิศ face = สิ่งที่ {@code base.getBlock().getRelative(face).getLocation()} คืน */
        private static Location relative(World world, Location base, BlockFace face) {
            return new Location(world,
                    base.getBlockX() + face.getModX(),
                    base.getBlockY() + face.getModY(),
                    base.getBlockZ() + face.getModZ());
        }
    }

    /**
     * โทโพโลยีเหมือน network อีกตัวไหม (ต้นทาง + สีกระจก + กระจกทุกก้อน + output ทุกตัว)
     * ใช้ตัดสินว่า re-discover แล้ว "ของเดิม" หรือเปล่า จะได้ไม่ต้องรื้อ reverse index ทุก pulse
     */
    public boolean sameTopologyAs(PipeNetwork other) {
        if (other == null) {
            return false;
        }
        return glassMaterial == other.glassMaterial
                && inputPiston.equals(other.inputPiston)
                && sourceContainer.equals(other.sourceContainer)
                && pipeBlocks.equals(other.pipeBlocks)
                && outputs.equals(other.outputs);
    }

    /**
     * รับช่วงล็อก busy จาก network ตัวก่อนหน้าของ input piston เดียวกัน
     * (ใช้ AtomicBoolean ตัวเดียวกันร่วมกัน → รอบที่ยังวิ่งค้างอยู่ปลดล็อกให้ตัวใหม่ได้ถูกต้อง)
     */
    public void adoptLockFrom(PipeNetwork previous) {
        if (previous != null) {
            this.busy = previous.busy;
        }
    }

    /**
     * ใช้ล็อก busy ตัวที่ผู้เรียกถือไว้แทนของตัวเอง — RedstoneTriggerListener ส่งล็อก "ประจำ input piston" มา
     * ซึ่งอยู่รอดแม้ cache ของท่อจะถูกล้าง ({@link #adoptLockFrom} รับช่วงได้เฉพาะตอนที่ยังมีตัวเก่าใน cache:
     * ถ้ามีบล็อกเปลี่ยนข้างท่อระหว่างรอบที่ยังวิ่งอยู่ ตัวเก่าหายไปแล้ว รอบใหม่จะได้ล็อกว่างแล้ววิ่งซ้อน)
     */
    public void useLock(AtomicBoolean lock) {
        if (lock != null) {
            this.busy = lock;
        }
    }

    public boolean tryAcquire() {
        return busy.compareAndSet(false, true);
    }

    public void release() {
        busy.set(false);
    }
}
