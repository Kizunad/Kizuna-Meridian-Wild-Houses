package dev.kizuna.meridian.wildhouses.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.Identifier;

/**
 * 一座切成几块的大件（剑劈崖、卧佛崖）：整座多大、哪些列有它的方块、各块落在整座坐标的哪里。
 * 轮廓不是方的，轮廓外的地形照旧，边上由 {@link GrandGround} 接坡。
 */
final class GrandSite {
    /** 边上接坡最远这么多格。 */
    static final int REACH = 16;
    private static final int CHUNK = 16;

    /** 一块：文件在 {@code data/<命名空间>/grand/<路径>.nbt}，offset 是它的 (0,0,0) 在整座坐标里的哪一格。 */
    record Part(Identifier file, BlockPos offset, Vec3i size) {
        static final Codec<Part> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Identifier.CODEC.fieldOf("file").forGetter(Part::file),
                BlockPos.CODEC.fieldOf("offset").forGetter(Part::offset),
                Vec3i.CODEC.fieldOf("size").forGetter(Part::size)
        ).apply(instance, Part::new));
    }

    static final Codec<GrandSite> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Vec3i.CODEC.fieldOf("size").forGetter(GrandSite::size),
            Codec.STRING.listOf().fieldOf("outline").forGetter(site -> site.outline),
            Part.CODEC.listOf(1, 512).fieldOf("parts").forGetter(GrandSite::parts)
    ).apply(instance, GrandSite::new));

    private final Vec3i size;
    /** 每排（z）一串十六进制：从西到东四列一位，高位在西。 */
    private final List<String> outline;
    private final List<Part> parts;
    /** 轮廓外每一列离轮廓几格（三分之一格一档），含往外 {@link #REACH} 格那一圈；轮廓里是 0。 */
    private final int[] away;
    private final List<BlockPos> rim = new ArrayList<>();

    private GrandSite(Vec3i size, List<String> outline, List<Part> parts) {
        this.size = size;
        this.outline = outline;
        this.parts = List.copyOf(parts);
        if (size.getX() % CHUNK != 0 || size.getZ() % CHUNK != 0 || outline.size() != size.getZ()
                || outline.stream().anyMatch(row -> row.length() * 4 != size.getX())) {
            throw new IllegalArgumentException("大件要按整区块切，轮廓要和大小对得上：" + size.toShortString());
        }
        if (parts.stream().anyMatch(part -> part.offset().getX() % CHUNK != 0 || part.offset().getZ() % CHUNK != 0)) {
            throw new IllegalArgumentException("大件每块的边要压在区块边上");
        }
        this.away = spread();
        for (int z = 0; z < size.getZ(); z++) {
            for (int x = 0; x < size.getX(); x++) {
                if (inside(x, z) && !(inside(x - 1, z) && inside(x + 1, z) && inside(x, z - 1) && inside(x, z + 1))) {
                    rim.add(new BlockPos(x, 0, z));
                }
            }
        }
    }

    Vec3i size() {
        return size;
    }

    List<Part> parts() {
        return parts;
    }

    /** 轮廓最外一圈的列。 */
    List<BlockPos> rim() {
        return rim;
    }

    /** 这一列有没有它的方块。 */
    boolean inside(int x, int z) {
        return x >= 0 && z >= 0 && x < size.getX() && z < size.getZ()
                && (Character.digit(outline.get(z).charAt(x >> 2), 16) >> (3 - (x & 3)) & 1) != 0;
    }

    /** 这一列离轮廓几格；轮廓里是 0，太远的是正无穷。 */
    double away(int x, int z) {
        int atX = x + REACH;
        int atZ = z + REACH;
        int width = size.getX() + 2 * REACH;
        if (atX < 0 || atZ < 0 || atX >= width || atZ >= size.getZ() + 2 * REACH) {
            return Double.POSITIVE_INFINITY;
        }
        return away[atZ * width + atX] / 3.0;
    }

    /** 来回两遍量出每列到轮廓的远近：直走一格算三，斜走一格算四。 */
    private int[] spread() {
        int width = size.getX() + 2 * REACH;
        int depth = size.getZ() + 2 * REACH;
        int[] far = new int[width * depth];
        Arrays.fill(far, 1 << 20);
        for (int z = 0; z < size.getZ(); z++) {
            for (int x = 0; x < size.getX(); x++) {
                if (inside(x, z)) {
                    far[(z + REACH) * width + x + REACH] = 0;
                }
            }
        }
        for (int turn = 0; turn < 2; turn++) {
            int step = turn == 0 ? 1 : -1;
            for (int i = 0; i < depth; i++) {
                int z = turn == 0 ? i : depth - 1 - i;
                for (int j = 0; j < width; j++) {
                    int x = turn == 0 ? j : width - 1 - j;
                    int best = far[z * width + x];
                    best = Math.min(best, get(far, width, depth, x - step, z) + 3);
                    for (int side = -1; side <= 1; side++) {
                        best = Math.min(best, get(far, width, depth, x + side, z - step) + (side == 0 ? 3 : 4));
                    }
                    far[z * width + x] = best;
                }
            }
        }
        return far;
    }

    private static int get(int[] far, int width, int depth, int x, int z) {
        return x < 0 || z < 0 || x >= width || z >= depth ? 1 << 20 : far[z * width + x];
    }
}
