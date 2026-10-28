package com.peakkup.pipeplugin;

import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * จัดเส้นทางของไอเทมหนึ่งชนิดผ่านท่อ โดยเคารพ filter gate
 * เดินแบบ BFS (ใกล้ก่อน) และที่ทางแยกเรียงทิศ หน้า->ซ้าย->ขวา->บน->ล่าง (ซ้ายก่อนขวา)
 * คืนรายการ output ที่ไอเทมนี้ไปถึงได้และผ่าน gate ของ output นั้น เรียงตามลำดับความสำคัญ
 *
 * <p>เดินบน {@link PipeNetwork.RouteGraph} (เลข index ที่ท่อคำนวณไว้ครั้งเดียวต่อโทโพโลยี) กับ gate ที่
 * {@link FrameIndex} resolve ไว้ครั้งเดียวต่อ pulse — ต่อหนึ่งชนิดไอเทมจึงเหลือแค่อ่านอาร์เรย์ + เทียบไอเทมกับ
 * frame ไม่สร้าง Block/Location และไม่ hash Location เลย สำคัญเพราะ extract เรียกเมธอดนี้ทีละชนิดในกล่อง
 * ต้นทาง และ sorter ที่ปลายทางเต็มจะเรียกครบทุกชนิดทุก pulse (เดิม ~1 µs ต่อกระจกหนึ่งก้อนต่อชนิด)
 *
 * <p><b>ลำดับการตรวจทุกขั้นต้องเหมือนรุ่นเดิมเป๊ะ</b> — รุ่นเดิมที่เดินด้วย Block/Location เก็บไว้เป็น
 * {@code LegacyPipeRouter} ในเทสต์ และ {@code PipeRouterEquivalenceTest} สุ่มท่อจาก NetworkDiscovery จริง
 * มาเทียบผลกันทุกครั้งที่รันเทสต์ ถ้าจะเปลี่ยนกฎ routing ต้องแก้ทั้งสองตัวพร้อมกันโดยตั้งใจ
 */
public final class PipeRouter {

    private final MatchMode matchMode;

    public PipeRouter(MatchMode matchMode) {
        this.matchMode = matchMode;
    }

    public List<PipeOutput> route(PipeNetwork net, ItemStack item, FrameIndex frames) {
        List<PipeOutput> result = new ArrayList<>();
        PipeNetwork.RouteGraph graph = net.routeGraph();
        if (graph.inputFacing < 0) {
            return result; // หาทิศของ input piston ไม่ได้ = ไม่รู้ว่า "หน้า" ของท่อคือทางไหน
        }
        FrameIndex.Gates gates = frames.gatesFor(graph);
        // gate การดูดที่ input piston: ถ้าไอเทมไม่ผ่าน frame บน input piston -> ดูดไม่ได้เลย
        if (!FrameIndex.passesGate(gates.input, item, matchMode)) {
            return result;
        }
        ItemStack[][] glassGates = gates.glass;
        ItemStack[][] outputGates = gates.outputs;
        int[] neighbour = graph.neighbour;
        int[] outStart = graph.outStart;

        // heading[g] = ทิศที่เดินเข้ากระจก g บวก 1 (0 = ยังไม่เคยเข้า) จึงเป็น visited ไปในตัว
        // แต่ละก้อนเข้าคิวได้ครั้งเดียว คิวจึงยาวไม่เกินจำนวนกระจก
        int glassCount = graph.glass.length;
        byte[] heading = new byte[glassCount];
        int[] queue = new int[glassCount];
        int head = 0;
        int tail = 0;

        // ทิศ "หน้า" ของท่อ = ออกจากต้นทาง (ตรงข้ามกับด้านที่ piston หันเข้ากล่อง)
        int rootHeading = Directions.OPPOSITE[graph.inputFacing];

        // เริ่มจากกระจกที่ติด input piston (ผ่าน gate ของกระจกก้อนแรก)
        for (int d : Directions.orderedIndex(rootHeading)) {
            int g = graph.start[d];
            if (g < 0) {
                continue;
            }
            if (glassGates != null && !FrameIndex.passesGate(glassGates[g], item, matchMode)) {
                continue;
            }
            if (heading[g] == 0) {
                heading[g] = (byte) (d + 1);
                queue[tail++] = g;
            }
        }

        // taken[id] = output เลขนี้อยู่ใน result แล้ว — แทน List#contains (output ที่ equals กันได้เลขเดียวกัน)
        boolean[] taken = null;
        while (head < tail) {
            int g = queue[head++];
            int h = heading[g] - 1;
            int base = g * 6;

            // เก็บ output ที่เกาะกระจกก้อนนี้ เรียงตามลำดับทิศ (รวมด้านหลังไว้ท้ายสุด)
            if (outStart[base] != outStart[base + 6]) {
                for (int d : Directions.orderedWithBackIndex(h)) {
                    for (int e = outStart[base + d], end = outStart[base + d + 1]; e < end; e++) {
                        int id = graph.outId[e];
                        if (outputGates != null && !FrameIndex.passesGate(outputGates[id], item, matchMode)) {
                            continue;
                        }
                        if (taken == null) {
                            taken = new boolean[graph.outPiston.length];
                        }
                        if (!taken[id]) {
                            taken[id] = true;
                            result.add(graph.outAt[e]);
                        }
                    }
                }
            }

            // ขยายต่อตามลำดับทิศ (ผ่าน gate ของกระจกก้อนถัดไป) — ก้อนที่ gate ไม่ผ่านไม่ถูกนับว่าเข้าแล้ว
            for (int d : Directions.orderedIndex(h)) {
                int next = neighbour[base + d];
                if (next < 0 || heading[next] != 0) {
                    continue;
                }
                if (glassGates != null && !FrameIndex.passesGate(glassGates[next], item, matchMode)) {
                    continue;
                }
                heading[next] = (byte) (d + 1);
                queue[tail++] = next;
            }
        }

        return result;
    }
}
