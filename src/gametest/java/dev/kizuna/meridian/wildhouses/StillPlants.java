package dev.kizuna.meridian.wildhouses;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.world.level.gamerules.GameRules;

/**
 * GameTest 服不跑随机刻：用例核的是「摆出来的和模板一致」，竹子、甘蔗、海带、藤自己长一节，草皮、铜、雪自己变样，都不归它管。
 * 只认 GameTest 服；这个类在测试源集里，不进发布包。
 */
public final class StillPlants implements ModInitializer {
    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (server instanceof GameTestServer) {
                server.getGameRules().set(GameRules.RANDOM_TICK_SPEED, 0, server);
            }
        });
    }
}
