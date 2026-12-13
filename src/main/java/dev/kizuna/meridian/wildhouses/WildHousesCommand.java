package dev.kizuna.meridian.wildhouses;

import com.mojang.brigadier.CommandDispatcher;
import dev.kizuna.meridian.wildhouses.api.WildHouse;
import dev.kizuna.meridian.wildhouses.api.WildSettlement;
import dev.kizuna.meridian.wildhouses.api.WildSettlements;
import java.util.Optional;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

/** 管理员查登记用：{@code /wildhouses here} 报脚下是哪座聚落哪间屋，{@code /wildhouses nearest} 报最近一座和各屋门位。 */
final class WildHousesCommand {
    private WildHousesCommand() {}

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("wildhouses")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("here").executes(context -> here(context.getSource())))
                .then(Commands.literal("nearest").executes(context -> nearest(context.getSource()))));
    }

    private static int here(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        BlockPos pos = BlockPos.containing(source.getPosition());
        Optional<WildSettlements.Located> located = WildSettlements.houseAt(level, pos);
        if (located.isPresent()) {
            source.sendSuccess(() -> Component.literal(located.get().settlement().id() + " / " + describe(located.get().house())), false);
            return 1;
        }
        Optional<WildSettlement> settlement = WildSettlements.containing(level, pos);
        source.sendSuccess(() -> Component.literal(settlement.map(found -> found.id() + "（屋外）").orElse("不在已登记的聚落里")), false);
        return settlement.isPresent() ? 1 : 0;
    }

    private static int nearest(CommandSourceStack source) {
        Optional<WildSettlement> settlement = WildSettlements.nearest(source.getLevel(), BlockPos.containing(source.getPosition()), null);
        if (settlement.isEmpty()) {
            source.sendSuccess(() -> Component.literal("本维度还没有登记的聚落"), false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal(settlement.get().id() + "，" + settlement.get().houses().size() + " 间"), false);
        for (WildHouse house : settlement.get().houses()) {
            source.sendSuccess(() -> Component.literal("  " + describe(house)), false);
        }
        return settlement.get().houses().size();
    }

    private static String describe(WildHouse house) {
        BlockPos entrance = house.entrance();
        return house.id() + (house.door() ? " 门 " : " 入口 ") + entrance.getX() + " " + entrance.getY() + " " + entrance.getZ()
                + " 朝向：" + facingName(house.facing());
    }

    private static String facingName(net.minecraft.core.Direction facing) {
        // 玩家看的是东南西北，不是方块朝向的英文名。
        return switch (facing) {
            case EAST -> "东";
            case SOUTH -> "南";
            case WEST -> "西";
            case NORTH -> "北";
            default -> facing.getSerializedName();
        };
    }
}
