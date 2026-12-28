package dev.kizuna.meridian.wildhouses.world;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.SoftReference;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 大件的一块读成紧凑的格子表，按 16×16 一柱切开。原版放模板时每个区块都把整块过一遍，十万格的块压九个区块就过九遍；
 * 这里一个区块只走自己那一柱。读过的留着，内存紧了由回收器收走，用到再读。
 */
final class GrandCells {
    private static final Map<Identifier, SoftReference<GrandCells>> READ = new ConcurrentHashMap<>();
    private static final int CHUNK = 16;
    /** 一格压成一个整数：x、z 各 4 位，y 8 位，余下是第几种方块。 */
    private static final int KIND = 16;

    private final BlockState[] kinds;
    private final int[][] columns;
    private final int across;

    private GrandCells(BlockState[] kinds, int[][] columns, int across) {
        this.kinds = kinds;
        this.columns = columns;
        this.across = across;
    }

    static GrandCells of(ResourceManager resources, Identifier file) {
        SoftReference<GrandCells> held = READ.get(file);
        GrandCells cells = held == null ? null : held.get();
        if (cells == null) {
            cells = read(resources, file);
            READ.put(file, new SoftReference<>(cells));
        }
        return cells;
    }

    /** 关服、数据包重载时忘掉读过的。 */
    static void forget() {
        READ.clear();
    }

    BlockState[] kinds() {
        return kinds;
    }

    /** 这块里从西往东第 x 柱、从北往南第 z 柱的格子。 */
    int[] column(int x, int z) {
        return columns[z * across + x];
    }

    static int x(int cell) {
        return cell & 15;
    }

    static int z(int cell) {
        return cell >> 4 & 15;
    }

    static int y(int cell) {
        return cell >> 8 & 255;
    }

    static int kind(int cell) {
        return cell >>> KIND;
    }

    private static GrandCells read(ResourceManager resources, Identifier file) {
        Identifier at = file.withPath(path -> "grand/" + path + ".nbt");
        CompoundTag tag;
        try (var in = resources.getResourceOrThrow(at).open()) {
            tag = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
        } catch (IOException e) {
            throw new UncheckedIOException("读不了大件的一块 " + at, e);
        }
        ListTag palette = tag.getListOrEmpty("palette");
        BlockState[] kinds = new BlockState[palette.size()];
        for (int i = 0; i < kinds.length; i++) {
            kinds[i] = NbtUtils.readBlockState(BuiltInRegistries.BLOCK, palette.getCompoundOrEmpty(i));
        }
        ListTag size = tag.getListOrEmpty("size");
        int across = Math.ceilDiv(size.getIntOr(0, 0), CHUNK);
        int[][] columns = new int[across * Math.ceilDiv(size.getIntOr(2, 0), CHUNK)][];
        ListTag blocks = tag.getListOrEmpty("blocks");
        int[] counts = new int[columns.length];
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1) {
                for (int i = 0; i < columns.length; i++) {
                    columns[i] = new int[counts[i]];
                    counts[i] = 0;
                }
            }
            for (int i = 0; i < blocks.size(); i++) {
                CompoundTag block = blocks.getCompoundOrEmpty(i);
                ListTag pos = block.getListOrEmpty("pos");
                int x = pos.getIntOr(0, 0);
                int y = pos.getIntOr(1, 0);
                int z = pos.getIntOr(2, 0);
                int column = z / CHUNK * across + x / CHUNK;
                if (pass == 1) {
                    columns[column][counts[column]] = block.getIntOr("state", 0) << KIND | y << 8 | z % CHUNK << 4 | x % CHUNK;
                }
                counts[column]++;
            }
        }
        return new GrandCells(kinds, columns, across);
    }
}
