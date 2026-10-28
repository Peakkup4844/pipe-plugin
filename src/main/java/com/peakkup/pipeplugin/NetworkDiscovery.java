package com.peakkup.pipeplugin;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.inventory.Inventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ค้นหาและตรวจสอบ "โทโพโลยี" ของท่อจาก sticky piston ด้วย BFS
 * เก็บกระจกสีเดียวกันทั้งหมด + output piston ทุกตัวที่ติดท่อ (รองรับหลาย output)
 * ไม่สนใจ filter ที่ขั้นนี้ — filter เป็นเรื่อง flow ของไอเทม อ่านสดตอนย้ายของ
 */
public final class NetworkDiscovery {

    static final BlockFace[] FACES = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST,
            BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
    };

    private final PipeConfig config;
    private final ContainerAccess containers;

    public NetworkDiscovery(PipeConfig config, ContainerAccess containers) {
        this.config = config;
        this.containers = containers;
    }

    /**
     * เหตุที่ค้นท่อไม่สำเร็จ "ทั้งที่หน้าตาเป็นท่อ" — แยกจากเคสทั่วไป (ยังสร้างไม่เสร็จ / ไม่ใช่ท่อ)
     * เพื่อให้ผู้เรียกบอกแอดมินได้ แทนที่ท่อจะเงียบไปเฉย ๆ เหมือนเดิม
     */
    public enum Problem {
        /** ไม่มีปัญหาที่ควรแจ้ง (ค้นสำเร็จ หรือยังไม่ครบเป็นท่อ เช่น ไม่มีกระจก/กล่อง/output) */
        NONE,
        /** มีกระจกที่อยู่ห่างจาก sticky piston (ตามทางท่อ) เกิน max-pipe-length */
        TOO_LONG,
        /** กระจกที่ต่อถึงกันรวมทั้งหมดเกินเพดานความปลอดภัย ({@link #maxPipeBlocks}) */
        TOO_LARGE,
        /** sticky piston แตะกระจกหลายสี และมีมากกว่าหนึ่งสีที่ต่อถึง output ได้ — ตัดสินไม่ได้ว่าท่อไหน */
        MIXED_COLOURS
    }

    /** ผลการค้นท่อ: network (null = ไม่ใช่ท่อที่ใช้ได้) + เหตุที่ควรแจ้ง + รายละเอียดประกอบข้อความ */
    public record Result(PipeNetwork network, Problem problem, String detail) {
        static Result of(PipeNetwork network) {
            return new Result(network, Problem.NONE, "");
        }

        static Result fail(Problem problem, String detail) {
            return new Result(null, problem, detail);
        }
    }

    /**
     * ค้นท่อจาก sticky piston นี้
     *
     * <p>sticky piston แตะกระจกได้หลายสี (ท่อหลายเส้นวางชิดกัน) — เดิมปฏิเสธทันทีแบบเงียบ ๆ
     * ท่อที่วางถี่จึงเสียทั้งแถว ตอนนี้ลองทีละสี ถ้ามีสีเดียวที่ต่อถึง output ได้ก็ใช้สีนั้น
     * ปฏิเสธเฉพาะเมื่อมีหลายสีที่ใช้ได้จริง (ตัดสินไม่ได้ว่าผู้เล่นหมายถึงท่อไหน) และแจ้งเหตุกลับไป
     */
    public Result discover(Block stickyPiston) {
        if (stickyPiston.getType() != Material.STICKY_PISTON) {
            return Result.of(null);
        }

        BlockFace facing = facingOf(stickyPiston);
        if (facing == null) {
            return Result.of(null);
        }
        Block source = stickyPiston.getRelative(facing);
        if (!isAllowedContainer(source)) {
            return Result.of(null);
        }

        // จัดกลุ่มกระจกที่ติด sticky piston ตามสี (ลำดับทิศคงที่ = ผลลัพธ์คงที่ทุก pulse)
        Map<Material, List<Block>> startByColour = new LinkedHashMap<>();
        for (BlockFace f : FACES) {
            Block n = stickyPiston.getRelative(f);
            Material m = n.getType();
            if (isPipeGlass(m)) {
                startByColour.computeIfAbsent(m, k -> new ArrayList<>()).add(n);
            }
        }
        if (startByColour.isEmpty()) {
            return Result.of(null);
        }

        PipeNetwork found = null;
        List<Material> usable = new ArrayList<>();
        Result firstProblem = null;
        for (Map.Entry<Material, List<Block>> e : startByColour.entrySet()) {
            Result r = walk(stickyPiston, source, e.getKey(), e.getValue());
            if (r.network() != null) {
                found = r.network();
                usable.add(e.getKey());
            } else if (firstProblem == null && r.problem() != Problem.NONE) {
                firstProblem = r;
            }
        }
        if (usable.size() > 1) {
            return Result.fail(Problem.MIXED_COLOURS, usable.toString());
        }
        if (found != null) {
            return Result.of(found);
        }
        return firstProblem != null ? firstProblem : Result.of(null);
    }

    /**
     * BFS กระจกสี glassColor จาก startGlass ทีละชั้น (ชั้น = ระยะตามทางท่อจาก sticky piston)
     * พร้อมเก็บ output ระหว่างทาง
     *
     * <p>{@code max-pipe-length} คือ<b>ความยาวท่อ</b> = ระยะของกระจกที่ไกลที่สุดตามทางท่อ
     * ไม่ใช่จำนวนกระจกรวมทุกกิ่ง — เดิมนับรวม เครื่องคัดแยกที่แตกกิ่งไป output หลาย ๆ ช่อง (filter)
     * จึงชนเพดานทั้งที่ไม่มีกิ่งไหนยาวเลย แล้วทั้งท่อหยุดทำงานเงียบ ๆ ส่วนจำนวนกระจกรวมยังมีเพดาน
     * แยกไว้ ({@link #maxPipeBlocks}) กันคนสร้างท่อเป็นก้อนมหึมาจนค้นทุก pulse แพงเกิน
     */
    private Result walk(Block stickyPiston, Block source, Material glassColor, List<Block> startGlass) {
        int maxLength = config.maxPipeLength();
        int maxBlocks = maxPipeBlocks(maxLength);

        Set<Location> visited = new HashSet<>();
        List<Block> frontier = new ArrayList<>();
        for (Block g : startGlass) {
            if (visited.add(g.getLocation())) {
                frontier.add(g);
            }
        }

        List<PipeOutput> outputs = new ArrayList<>();
        Map<Location, List<PipeOutput>> outputsByGlass = new HashMap<>();
        // piston -> output ของมัน: piston ตัวเดียวอาจติดกระจกหลายก้อน ต้องผูกกับ "ทุกก้อน"
        // (เดิมผูกแค่ก้อนแรกที่ค้นเจอ ถ้า filter บนก้อนนั้นกันไอเทมไว้ output นี้จะไปไม่ถึงเลย
        // ทั้งที่อีกก้อนที่ติด piston ตัวเดียวกันปล่อยให้ผ่าน)
        Map<Location, PipeOutput> outputByPiston = new HashMap<>();

        for (int depth = 1; !frontier.isEmpty(); depth++) {
            if (depth > maxLength) {
                return Result.fail(Problem.TOO_LONG, String.valueOf(maxLength));
            }
            List<Block> next = new ArrayList<>();
            for (Block glass : frontier) {
                Location glassLoc = glass.getLocation();
                for (BlockFace f : FACES) {
                    Block n = glass.getRelative(f);
                    Material nm = n.getType();

                    // เจอ output piston (piston ธรรมดา หันเข้า container)
                    if (nm == Material.PISTON) {
                        Location pistonLoc = n.getLocation();
                        PipeOutput out = outputByPiston.get(pistonLoc);
                        if (out == null) {
                            out = outputAt(glassLoc, n);
                            if (out == null) {
                                continue;
                            }
                            outputs.add(out);
                            outputByPiston.put(pistonLoc, out);
                        }
                        outputsByGlass.computeIfAbsent(glassLoc, k -> new ArrayList<>()).add(out);
                        continue;
                    }

                    // ขยาย BFS ผ่านกระจกสีเดียวกัน
                    if (nm == glassColor && visited.add(n.getLocation())) {
                        if (visited.size() > maxBlocks) {
                            return Result.fail(Problem.TOO_LARGE, String.valueOf(maxBlocks));
                        }
                        next.add(n);
                    }
                }
            }
            frontier = next;
        }

        if (outputs.isEmpty()) {
            return Result.of(null); // ไม่มี output (ยังสร้างไม่เสร็จ) -> ไม่ต้องแจ้ง
        }

        return Result.of(new PipeNetwork(
                stickyPiston.getLocation(),
                source.getLocation(),
                glassColor,
                visited,
                outputs,
                outputsByGlass
        ));
    }

    /**
     * true = กล่องที่ sticky piston นี้หันเข้า "ว่างแน่ ๆ" — pulse นี้ไม่มีอะไรให้ย้าย
     *
     * <p>ให้ผู้เรียกตัดงานทั้งรอบทิ้งก่อนค้นท่อ: ท่อที่ต่อ clock ไว้แต่กล่องต้นทางว่าง (เจอบ่อย) เดิมยังค้นท่อใหม่
     * ทั้งเส้น + ไล่ entity ทุกตัวใน chunk หา item frame ทุก pulse ทั้งที่รู้ได้ตั้งแต่ต้นว่าไม่มีของให้ย้าย
     * ไม่เปลี่ยนผลลัพธ์: ตอน extract ก็อ่าน inventory ตัวเดียวกันนี้ ถ้ามันว่างก็ไม่มีอะไรถูกดูดอยู่ดี
     *
     * <p>ไม่แน่ใจเมื่อไหร่ตอบ false (ไม่มีทิศ / กล่องที่ท่อห้ามแตะ / อ่านไม่ได้) ให้ {@link #discover} ตัดสินตามปกติ
     */
    public boolean sourceIsEmpty(Block stickyPiston) {
        BlockFace facing = facingOf(stickyPiston);
        if (facing == null) {
            return false;
        }
        try {
            Inventory inv = containers.inventoryOf(stickyPiston.getRelative(facing));
            return inv != null && inv.isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** output ของ piston นี้ (ที่เกาะกระจก glass) หรือ null ถ้าไม่ได้หันเข้ากล่องที่ใช้ได้ */
    private PipeOutput outputAt(Location glass, Block piston) {
        BlockFace pf = facingOf(piston);
        if (pf == null) {
            return null;
        }
        Block dest = piston.getRelative(pf);
        if (!isAllowedContainer(dest)) {
            return null;
        }
        return new PipeOutput(glass, piston.getLocation(), dest.getLocation(), dest.getType());
    }

    /**
     * เพดานจำนวนกระจกรวมของท่อหนึ่งเส้น — กันต้นทุนการค้นต่อ pulse ไม่ให้บานปลาย
     * ให้ใหญ่กว่าความยาวท่อมากพอสำหรับเครื่องคัดแยกหลายกิ่ง (16 เท่าของ max-pipe-length)
     */
    static int maxPipeBlocks(int maxLength) {
        return (int) Math.min(Integer.MAX_VALUE, (long) maxLength * 16);
    }

    boolean isAllowedContainer(Block block) {
        return containers.isUsable(block);
    }

    public static BlockFace facingOf(Block block) {
        BlockData data = block.getBlockData();
        return (data instanceof Directional dir) ? dir.getFacing() : null;
    }

    public static boolean isPipeGlass(Material m) {
        if (m == Material.GLASS || m == Material.TINTED_GLASS) {
            return true;
        }
        String name = m.name();
        return name.endsWith("STAINED_GLASS") && !name.endsWith("PANE");
    }
}
