package dev.kizuna.meridian.wildhouses.mixin;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** 世界生成线程上看一个区块在不在内存里、生成到哪一步：原版给别的线程读的那份表没有公开。 */
@Mixin(ChunkMap.class)
public interface ChunkMapAccess {
    @Invoker("getVisibleChunkIfPresent")
    ChunkHolder meridian_wild_houses$visible(long pos);
}
