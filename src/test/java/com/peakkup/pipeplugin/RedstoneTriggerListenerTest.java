package com.peakkup.pipeplugin;

import com.peakkup.pipeplugin.listener.RedstoneTriggerListener;
import com.tcoded.folialib.FoliaLib;
import com.tcoded.folialib.impl.PlatformScheduler;
import com.tcoded.folialib.wrapper.task.WrappedTask;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * เทสต์การจับ redstone ที่จ่ายเข้า sticky piston — เคส "ไฟผ่านบล็อกทึบ" (ปุ่มติดบล็อกข้าง piston),
 * ไฟที่เข้าทางหัว piston (ต้นทาง), สถานะไฟที่ค้างเมื่อแหล่งไฟถูกทุบ และ rate limit ที่นับเป็น game tick
 *
 * <p>เหมือนเซิร์ฟจริง: ตอนอีเวนต์ยิง ไฟยังไม่ถูกเขียนลงโลก ({@link #press} จ่ายไฟหลังส่งอีเวนต์) แล้วงานเช็คไฟ
 * ถูก queue ไว้รันทีหลัง ({@link #runQueued})
 */
class RedstoneTriggerListenerTest {

    private final GridWorld w = new GridWorld();
    private final Map<String, Material> types = new HashMap<>();

    private final FoliaLib foliaLib = mock(FoliaLib.class);
    private final PlatformScheduler scheduler = mock(PlatformScheduler.class);
    private final NetworkDiscovery discovery = mock(NetworkDiscovery.class);
    private final ItemTransferService transfer = mock(ItemTransferService.class);
    private final PipeConfig config = mock(PipeConfig.class);
    private final List<Consumer<WrappedTask>> queued = new ArrayList<>();

    RedstoneTriggerListenerTest() {
        when(foliaLib.getScheduler()).thenReturn(scheduler);
        when(scheduler.runAtLocation(any(Location.class), any())).thenAnswer(call -> {
            queued.add(call.getArgument(1));
            return new CompletableFuture<>();
        });
        when(config.minPulseIntervalTicks()).thenReturn(0);
    }

    private void set(int x, int y, int z, Material m) {
        types.put(x + "," + y + "," + z, m);
    }

    private void bake() {
        for (int x = -4; x <= 4; x++) {
            for (int y = -4; y <= 4; y++) {
                for (int z = -4; z <= 4; z++) {
                    when(w.block(x, y, z).getType())
                            .thenReturn(types.getOrDefault(x + "," + y + "," + z, Material.AIR));
                }
            }
        }
    }

    private RedstoneTriggerListener listener() {
        return new RedstoneTriggerListener(foliaLib, new NetworkRegistry(), discovery, transfer, config,
                mock(PipeLang.class), Logger.getLogger("test"));
    }

    /** sticky piston (0,0,0) หันเข้ากล่องทิศเหนือ มีกระจกท่อติดด้านตะวันออก */
    private Block pipeInput() {
        set(0, 0, -1, Material.CHEST);
        set(0, 0, 0, Material.STICKY_PISTON);
        w.setFacing(0, 0, 0, BlockFace.NORTH);
        set(1, 0, 0, Material.LIME_STAINED_GLASS);
        return w.block(0, 0, 0);
    }

    /**
     * ไฟเข้า piston (0,0,0) ทางด้าน face = บล็อกข้างทางด้านนั้นส่งสัญญาณเข้ามา (hasSignal(pos + face, face))
     * — ตั้ง {@code isBlockIndirectlyPowered()} ของ piston ให้ตรงกับของจริงด้วย (= มีไฟเข้าด้านไหนก็ได้ รวมด้านหัว)
     * เทสต์จึงจับได้ถ้าโค้ดกลับไปนับไฟด้านหัว
     */
    private void powerFrom(BlockFace face, boolean on) {
        when(w.block(face.getModX(), face.getModY(), face.getModZ()).isBlockFacePowered(face)).thenReturn(on);
        if (on) {
            poweredFaces.add(face);
        } else {
            poweredFaces.remove(face);
        }
        boolean any = !poweredFaces.isEmpty();
        when(w.block(0, 0, 0).isBlockIndirectlyPowered()).thenReturn(any);
        when(w.block(0, 0, 0).isBlockPowered()).thenReturn(any);
    }

    private final java.util.Set<BlockFace> poweredFaces = java.util.EnumSet.noneOf(BlockFace.class);

    /** อุปกรณ์ที่ (x,y,z) เปลี่ยนไฟ: อีเวนต์ยิง "ก่อน" ค่าไฟใหม่ถูกเขียนลงโลก แล้วงานเช็คไฟค่อยรัน */
    private void press(RedstoneTriggerListener l, int x, int y, int z, BlockFace into, boolean on) {
        l.onRedstone(new BlockRedstoneEvent(w.block(x, y, z), on ? 0 : 15, on ? 15 : 0));
        powerFrom(into, on);
        runQueued();
    }

    private void runQueued() {
        List<Consumer<WrappedTask>> now = new ArrayList<>(queued);
        queued.clear();
        for (Consumer<WrappedTask> task : now) {
            task.accept(mock(WrappedTask.class));
        }
    }

    private PipeNetwork network() {
        return new PipeNetwork(w.loc(0, 0, 0), w.loc(0, 0, -1), Material.LIME_STAINED_GLASS,
                Set.of(w.loc(1, 0, 0)), List.of(), Map.of());
    }

    @Test
    void buttonOnSolidBlockNextToPistonTriggersPipe() {
        Block piston = pipeInput();
        set(0, 0, 1, Material.STONE);          // บล็อกทึบข้าง piston
        set(0, 0, 2, Material.STONE_BUTTON);   // ปุ่มติดบล็อกนั้น (ห่าง piston 2 บล็อก)
        bake();
        PipeNetwork net = network();
        when(discovery.discover(piston)).thenReturn(NetworkDiscovery.Result.of(net));

        press(listener(), 0, 0, 2, BlockFace.SOUTH, true); // ไฟเข้าทางบล็อกทึบด้านใต้

        verify(scheduler).runAtLocation(eq(w.loc(0, 0, 0)), any());
        verify(transfer).transfer(net);
    }

    @Test
    void buttonTouchingPistonStillTriggers() {
        pipeInput();
        set(0, 1, 0, Material.STONE_BUTTON);
        bake();

        listener().onRedstone(new BlockRedstoneEvent(w.block(0, 1, 0), 0, 15));

        verify(scheduler).runAtLocation(eq(w.loc(0, 0, 0)), any());
    }

    @Test
    void powerComingInThroughThePistonsHeadDoesNotTrigger() {
        // ต้นทางเป็น trapped chest: ผู้เล่นเปิดกล่อง -> CraftBukkit ยิง BlockRedstoneEvent ที่กล่อง และกล่องจ่ายไฟเข้าหัว piston
        // piston ใน vanilla ไม่นับไฟด้านหัว — เดิมท่อดูดของออกจากกล่องที่ผู้เล่นกำลังเปิดอยู่
        Block piston = pipeInput();
        set(0, 0, -1, Material.TRAPPED_CHEST);
        bake();
        PipeNetwork built = network();
        when(discovery.discover(piston)).thenReturn(NetworkDiscovery.Result.of(built));

        press(listener(), 0, 0, -1, BlockFace.NORTH, true);

        verify(discovery, never()).discover(any());
        verify(transfer, never()).transfer(any());
    }

    @Test
    void headPowerDoesNotSwallowARealPulse() {
        // ต้นทางมีไฟค้าง (trapped chest เปิดค้าง) ระหว่างนั้นคันโยกของท่อเองต้องยังสั่งงานได้
        Block piston = pipeInput();
        set(0, 0, -1, Material.TRAPPED_CHEST);
        set(0, 1, 0, Material.LEVER);
        bake();
        PipeNetwork net = network();
        when(discovery.discover(piston)).thenReturn(NetworkDiscovery.Result.of(net));
        RedstoneTriggerListener l = listener();

        press(l, 0, 0, -1, BlockFace.NORTH, true); // เปิดกล่อง
        verify(transfer, never()).transfer(any());

        press(l, 0, 1, 0, BlockFace.UP, true);     // คันโยกจริงของท่อ
        verify(transfer, times(1)).transfer(net);
    }

    @Test
    void aPowerSourceBrokenWhileOnDoesNotSwallowTheNextPulse() {
        // ทุบคันโยกที่เปิดอยู่ไม่ยิง BlockRedstoneEvent — เดิมสถานะ "มีไฟ" ค้าง คันโยกอันใหม่กดครั้งแรกจึงไม่เกิดอะไร
        Block piston = pipeInput();
        set(0, 1, 0, Material.LEVER);
        bake();
        PipeNetwork net = network();
        when(discovery.discover(piston)).thenReturn(NetworkDiscovery.Result.of(net));
        RedstoneTriggerListener l = listener();

        press(l, 0, 1, 0, BlockFace.UP, true);
        verify(transfer, times(1)).transfer(net);

        l.onBreak(new BlockBreakEvent(w.block(0, 1, 0), mock(Player.class)));
        powerFrom(BlockFace.UP, false); // คันโยกหายไปแล้ว
        runQueued();

        press(l, 0, 1, 0, BlockFace.UP, true); // คันโยกอันใหม่
        verify(transfer, times(2)).transfer(net);
    }

    @Test
    void anAlreadyPoweredPistonDoesNotFireOnAnUnrelatedRedstoneChange() {
        // คันโยกเปิดค้างตั้งแต่ก่อนรีสตาร์ต แล้วมี redstone อะไรสักอย่างขยับข้าง ๆ: ไม่ใช่ขอบขาขึ้น ห้ามยิงรอบผี
        Block piston = pipeInput();
        set(0, 1, 0, Material.LEVER);
        set(0, -1, 0, Material.COMPARATOR);
        bake();
        powerFrom(BlockFace.UP, true);
        PipeNetwork built = network();
        when(discovery.discover(piston)).thenReturn(NetworkDiscovery.Result.of(built));

        RedstoneTriggerListener l = listener();
        l.onRedstone(new BlockRedstoneEvent(w.block(0, -1, 0), 0, 1));
        runQueued();

        verify(transfer, never()).transfer(any());
    }

    @Test
    void theRateLimitCountsGameTicksNotWallClockTime() {
        Block piston = pipeInput();
        set(0, 1, 0, Material.LEVER);
        bake();
        PipeNetwork net = network();
        when(discovery.discover(piston)).thenReturn(NetworkDiscovery.Result.of(net));
        when(config.minPulseIntervalTicks()).thenReturn(4);
        AtomicLong tick = new AtomicLong(100);
        when(w.world.getGameTime()).thenAnswer(call -> tick.get());
        RedstoneTriggerListener l = listener();

        press(l, 0, 1, 0, BlockFace.UP, true);  // tick 100 -> ยิง
        press(l, 0, 1, 0, BlockFace.UP, false);
        tick.set(104);
        press(l, 0, 1, 0, BlockFace.UP, true);  // ห่างครบ 4 tick พอดี -> ยิง (ไม่ขึ้นกับว่า tick นั้นสั้นแค่ไหน)
        press(l, 0, 1, 0, BlockFace.UP, false);
        tick.set(107);
        press(l, 0, 1, 0, BlockFace.UP, true);  // ห่าง 3 tick -> ถูกจำกัด

        verify(transfer, times(2)).transfer(net);
    }

    @Test
    void emptySourceNeverTransfersAndOnlyRediscoversWhileUncached() {
        // ท่อต่อ clock ไว้แต่กล่องต้นทางว่าง: ไม่สแกน frame/ไม่ย้ายของเลย แต่ถ้ายังไม่มีใน cache ต้องค้นหนึ่งครั้ง
        // (หลังรีสตาร์ต/ถูกล้าง) ให้ PistonGuard รู้จักบล็อกของท่อ — ครั้งต่อ ๆ ไปใช้ cache ไม่ค้นซ้ำ
        Block piston = pipeInput();
        set(0, 1, 0, Material.STONE_BUTTON);
        bake();
        when(discovery.sourceIsEmpty(piston)).thenReturn(true);
        PipeNetwork built = network();
        when(discovery.discover(piston)).thenReturn(NetworkDiscovery.Result.of(built));
        RedstoneTriggerListener l = listener();

        press(l, 0, 1, 0, BlockFace.UP, true);
        press(l, 0, 1, 0, BlockFace.UP, false);
        press(l, 0, 1, 0, BlockFace.UP, true);

        verify(discovery, times(1)).discover(piston);
        verify(transfer, never()).transfer(any());
    }

    @Test
    void powerDoesNotPassThroughGlassOrAir() {
        // กระจก/อากาศไม่นำไฟใน vanilla -> ไม่ต้อง (และไม่ควร) ไปเช็ค piston ที่อยู่ถัดไป
        pipeInput();
        set(-1, 0, 0, Material.GLASS);
        set(-2, 0, 0, Material.STONE_BUTTON); // ปุ่ม - กระจก - piston
        set(0, 0, 2, Material.STONE_BUTTON);  // ปุ่ม - อากาศ - piston
        bake();

        RedstoneTriggerListener l = listener();
        l.onRedstone(new BlockRedstoneEvent(w.block(-2, 0, 0), 0, 15));
        l.onRedstone(new BlockRedstoneEvent(w.block(0, 0, 2), 0, 15));

        verify(scheduler, never()).runAtLocation(any(Location.class), any());
    }
}
