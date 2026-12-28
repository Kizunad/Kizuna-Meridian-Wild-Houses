package dev.kizuna.meridian.wildhouses.world;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 开服时在后台把整地要走的类先定义好（12-07 实测：头一回开活，一刻 8 ms 全花在读 jar、定义类上）。
 * 本模组服务端的类（不含客户端和混入）全部定义一遍，不跑静态初始化；再把整地开活要走的容器和算法预演一遍。
 * 预载没完之前整地不开工（{@link #ready()}）。
 */
public final class ClassWarmup {
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_wild_houses");
    private static final String PACKAGE = "dev/kizuna/meridian/wildhouses/";
    private static final String PACKAGE_DOTS = "dev.kizuna.meridian.wildhouses.world.";
    private static volatile CompletableFuture<Void> running = CompletableFuture.completedFuture(null);

    private ClassWarmup() { }

    /** 开服时调：后台定义类，立刻返回。 */
    public static void start() {
        running = CompletableFuture.runAsync(ClassWarmup::classes, Util.backgroundExecutor());
    }

    /** 预载跑完了（或者没开过）。 */
    public static boolean ready() {
        return running.isDone();
    }

    private static void classes() {
        long began = System.nanoTime();
        var loader = ClassWarmup.class.getClassLoader();
        var names = new ArrayList<String>();
        var mod = FabricLoader.getInstance().getModContainer("meridian_wild_houses");
        if (mod.isEmpty()) {
            return;
        }
        for (Path root : mod.get().getRootPaths()) {
            Path folder = root.resolve(PACKAGE);
            if (!Files.isDirectory(folder)) {
                continue;
            }
            try (var files = Files.walk(folder)) {
                files.map(path -> folder.relativize(path).toString().replace('\\', '/'))
                        .filter(name -> name.endsWith(".class") && !name.contains("client/") && !name.contains("mixin/"))
                        .forEach(name -> names.add((PACKAGE + name.substring(0, name.length() - 6)).replace('/', '.')));
            } catch (Exception error) {
                LOGGER.debug("预载类：列 {} 失败", folder, error);
            }
        }
        int loaded = 0;
        for (String name : names) {
            try {
                Class.forName(name, false, loader);
                loaded++;
            } catch (Throwable error) {
                LOGGER.debug("预载类：{} 没载上", name, error);
            }
        }
        // 整地每刻要走的几个类连上、校验、跑完静态初始化（只定义不连的话，头一回开活、头一回布外圈仍在主线程上连类：
        // 12-10 整仓实测开活一刻 12.58 ms、布外圈 4.75 ms）。这几个类的静态字段只是空容器和日志，不碰世界。
        for (String name : List.of(PACKAGE_DOTS + "SettlementGroundwork", PACKAGE_DOTS + "SettlementGroundwork$Job",
                PACKAGE_DOTS + "SettlementGroundwork$Ring", PACKAGE_DOTS + "SettlementGroundwork$Relight", PACKAGE_DOTS + "SettlementGroundwork$Feller",
                PACKAGE_DOTS + "ForeignLeaves", PACKAGE_DOTS + "GroundSettings")) {
            try {
                Class.forName(name, true, loader);
            } catch (Throwable error) {
                LOGGER.debug("预载类：{} 没连上", name, error);
            }
        }
        for (String name : List.of("it.unimi.dsi.fastutil.longs.LongArrayList", "it.unimi.dsi.fastutil.longs.LongOpenHashSet",
                "it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap", "it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue")) {
            try {
                Class.forName(name, true, loader);
            } catch (Throwable ignored) {
                // 少一个不碍事，只是那一刻慢一点
            }
        }
        try {
            SettlementGroundwork.rehearse();
        } catch (Throwable error) {
            LOGGER.warn("整地预演没走完，头一座聚落开工那一刻会慢一点", error);
        }
        LOGGER.info("预载类：{} 个，用了 {} ms", loaded, (System.nanoTime() - began) / 1_000_000);
    }
}
