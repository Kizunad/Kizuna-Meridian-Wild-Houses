package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import dev.kizuna.meridian.wildhouses.api.SitePlacement;
import dev.kizuna.meridian.wildhouses.api.WildWorldgen;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/**
 * 老存档更新后才有镇：候选点的占地里有区块生成过就作废，只定一次、记进存档、以后不翻；生成线程（SitePlacement）
 * 和镇自己挑址（openSites）看到同一份结论。
 */
public final class SiteLedgerGameTest {
    private static final int REACH = 2;

    @GameTest
    public void candidatesOverGeneratedGroundAreClosedOnceAndForAll(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        // 每次跑换一个候选表名：账记在测试世界的存档里，跑第二遍不该看到上一遍的结论。
        Identifier id = Identifier.fromNamespaceAndPath("meridian_wild_houses_gametest", "ledger_probe_" + System.nanoTime());
        ChunkPos old = ChunkPos.containing(test.absolutePos(net.minecraft.core.BlockPos.ZERO));
        // 远处没人去过的地：每次跑挪一挪，不和上一遍载入过的撞。
        int far = 2_900 + (int) Math.floorMod(System.nanoTime(), 50L) * 8;
        ChunkPos fresh = new ChunkPos(far, -far);
        test.assertTrue(SiteLedger.generatedAround(level, old, REACH + SiteLedger.MARGIN).isPresent(), "测试场地的区块不算生成过");
        test.assertTrue(SiteLedger.generatedAround(level, fresh, REACH + SiteLedger.MARGIN).isEmpty(), "远处的地已经生成过，换个地方");

        SiteLedger ledger = SiteLedger.of(level);
        test.assertFalse(ledger.decideOne(level, id, old, REACH), "压在生成过的区块上的候选点没作废");
        test.assertTrue(ledger.decideOne(level, id, fresh, REACH), "没生成过的候选点作废了");

        // 以后玩家走到那里、区块生成了，结论也不翻（不然路网推算和生成线程会前后不一）。
        level.getChunk(fresh.x() + 1, fresh.z());
        test.assertTrue(SiteLedger.generatedAround(level, fresh, REACH + SiteLedger.MARGIN).isPresent(), "对照：载入后应当算生成过");
        test.assertTrue(ledger.decideOne(level, id, fresh, REACH), "区块生成以后结论翻了");

        // 存档读回来结论照旧。
        var saved = SiteLedger.CODEC.encodeStart(NbtOps.INSTANCE, ledger).getOrThrow();
        SiteLedger read = SiteLedger.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow();
        test.assertTrue(read.decision(id, old).equals(java.util.Optional.of(false))
                && read.decision(id, fresh).equals(java.util.Optional.of(true)), "存档读回来结论变了");

        // 九点全作废（这里用一个点代表）：按外圈往外找，第一圈也压着生成过的地，第二圈有空地，就用第二圈里没作废的；
        // 第三圈用不着、不去定。发布以后镇挑址和生成线程都只看到第二圈那几个。
        ChunkPos ring1 = new ChunkPos(old.x() + 1, old.z());
        ChunkPos ring2a = new ChunkPos(fresh.x() + 40, fresh.z());
        ChunkPos ring2b = new ChunkPos(fresh.x() + 80, fresh.z());
        ChunkPos ring3 = new ChunkPos(fresh.x() + 120, fresh.z());
        WildWorldgen.Sites rings = new WildWorldgen.Sites() {
            @Override
            public List<ChunkPos> candidates(long seed) {
                return List.of(old);
            }

            @Override
            public int reach() {
                return REACH;
            }

            @Override
            public List<ChunkPos> ring(long seed, int ring) {
                return switch (ring) {
                    case 1 -> List.of(ring1);
                    case 2 -> List.of(ring2a, ring2b);
                    case 3 -> List.of(ring3);
                    default -> List.of();
                };
            }
        };
        Identifier outward = Identifier.fromNamespaceAndPath("meridian_wild_houses_gametest", "ledger_rings_" + System.nanoTime());
        WildWorldgen.registerSites(outward, rings);
        SiteLedger.decide(level);
        test.assertTrue(WildWorldgen.openSites(outward, level.getSeed()).equals(List.of(ring2a, ring2b)),
                "全作废以后外扩得到 " + WildWorldgen.openSites(outward, level.getSeed()));
        test.assertTrue(new SitePlacement(outward).open(level.getSeed()).equals(List.of(ring2a, ring2b)), "散布看到的不一样");
        test.assertTrue(ledger.decision(outward, ring1).equals(java.util.Optional.of(false)), "第一圈压着生成过的地没作废");
        test.assertTrue(ledger.decision(outward, ring3).isEmpty(), "用不着的第三圈也去定了");
        // 选定后不再改：第二圈的地后来生成了，再开服还是这两个。
        level.getChunk(ring2a.x(), ring2a.z());
        SiteLedger.decide(level);
        test.assertTrue(WildWorldgen.openSites(outward, level.getSeed()).equals(List.of(ring2a, ring2b)), "再开服外扩的结果变了");
        test.assertTrue(WildWorldgen.openSites(outward, level.getSeed() + 1).equals(List.of(old)), "别的种子不该受影响");

        // 外圈到头（候选方的距离上限）还没有空地：这个存档没有这座。
        Identifier capped = Identifier.fromNamespaceAndPath("meridian_wild_houses_gametest", "ledger_capped_" + System.nanoTime());
        WildWorldgen.registerSites(capped, new WildWorldgen.Sites() {
            @Override
            public List<ChunkPos> candidates(long seed) {
                return List.of(old);
            }

            @Override
            public int reach() {
                return REACH;
            }

            @Override
            public List<ChunkPos> ring(long seed, int ring) {
                return ring == 1 ? List.of(ring1) : List.of();
            }
        });
        SiteLedger.decide(level);
        test.assertTrue(WildWorldgen.openSites(capped, level.getSeed()).isEmpty(), "到上限还给出了候选点");
        test.succeed();
    }
}
