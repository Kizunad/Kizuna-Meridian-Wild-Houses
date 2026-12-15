package dev.kizuna.meridian.wildhouses.world;

import dev.kizuna.meridian.wildhouses.WildHousesMod;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 模板 NBT 开服时在后台线程预读并缓存（用户 12-03）：区块生成线程头一回放聚落时不再读盘、解压。
 * 原版的结构模板管理器本来就是并发表，世界生成线程也在读它。
 */
public final class TemplatePreload {
    private static final Logger LOGGER = LoggerFactory.getLogger(WildHousesMod.MOD_ID);
    private static final String FOLDER = "structure";
    private static final String SUFFIX = ".nbt";

    /** 要预读的模板命名空间：本模组，加上用本仓结构件的别的仓。 */
    private static final java.util.Set<String> NAMESPACES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static {
        NAMESPACES.add(WildHousesMod.MOD_ID);
    }

    private TemplatePreload() {}

    /** 别的仓的模板也一起预读（在它的模组初始化时调）。 */
    public static void include(String namespace) {
        NAMESPACES.add(namespace);
    }

    public static void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(TemplatePreload::preload);
        // 数据包重载会清掉原版的模板缓存，重载完再读一遍。
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resources, success) -> {
            if (success) {
                preload(server);
            }
        });
    }

    /** 本模组和登记过的命名空间的全部模板：后台读，不等；读完记一行日志。 */
    static CompletableFuture<Void> preload(MinecraftServer server) {
        var manager = server.getStructureManager();
        var files = server.getResourceManager().listResources(FOLDER,
                id -> NAMESPACES.contains(id.getNamespace()) && id.getPath().endsWith(SUFFIX));
        var ids = new ArrayList<Identifier>();
        for (var file : files.keySet()) {
            String path = file.getPath().substring(FOLDER.length() + 1, file.getPath().length() - SUFFIX.length());
            ids.add(Identifier.fromNamespaceAndPath(file.getNamespace(), path));
        }
        long began = System.nanoTime();
        var reads = new ArrayList<CompletableFuture<Long>>();
        for (var id : ids) {
            reads.add(CompletableFuture.supplyAsync(() -> {
                long start = System.nanoTime();
                manager.get(id);
                return System.nanoTime() - start;
            }, Util.backgroundExecutor()));
        }
        return CompletableFuture.allOf(reads.toArray(CompletableFuture[]::new)).thenRun(() -> {
            long slowest = reads.stream().mapToLong(CompletableFuture::join).max().orElse(0);
            LOGGER.info("模板预读：{} 份，用了 {} ms，最慢一份 {} ms", ids.size(), (System.nanoTime() - began) / 1_000_000,
                    slowest / 1_000_000);
        });
    }
}
