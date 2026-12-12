package dev.kizuna.meridian.wildhouses.world;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * 聚落落地整地的几个数，读 jar 里的 {@code meridian_wild_houses/ground.json}（用户 12-03：地基最多填几格等写在配置里）。
 *
 * @param maxFill     地基往下最多填几格，再深的（崖边、深坑）不硬填
 * @param treeMargin  占地外扩几格以内碰到的树整棵清掉
 * @param apronDepth  出口外清出几格平地
 * @param apronHalf   出口两侧各多清几格
 * @param edgeBlend   占地边上几格渐渐接回原地面
 * @param blendLimit  地面和地基高差超过这么多格就是崖，不硬接
 * @param tickMillis  整地一刻最多用几毫秒
 */
public record GroundSettings(int maxFill, int treeMargin, int apronDepth, int apronHalf, int edgeBlend, int blendLimit,
                             double tickMillis) {
    private static final String RESOURCE = "/meridian_wild_houses/ground.json";
    private static GroundSettings current;

    public static GroundSettings current() {
        if (current == null) {
            current = load();
        }
        return current;
    }

    /** 整地一刻的软上限（纳秒）：留四分之一给最后一小件。 */
    public long softNanos() {
        return (long) (tickMillis * 0.75 * 1_000_000);
    }

    /** 整地要动到的最远一圈：清树和接坡里大的那个。 */
    public int reach() {
        return Math.max(treeMargin, apronDepth + edgeBlend);
    }

    private static GroundSettings load() {
        try (InputStream in = GroundSettings.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("缺少 " + RESOURCE);
            }
            JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject foundation = root.getAsJsonObject("foundation");
            JsonObject trees = root.getAsJsonObject("trees");
            JsonObject door = root.getAsJsonObject("door");
            JsonObject edge = root.getAsJsonObject("edge");
            JsonObject paving = root.getAsJsonObject("paving");
            return new GroundSettings(foundation.get("max_depth").getAsInt(), trees.get("margin").getAsInt(),
                    door.get("apron_depth").getAsInt(), door.get("apron_half_width").getAsInt(), edge.get("blend").getAsInt(),
                    edge.get("cliff").getAsInt(), paving.get("tick_millis").getAsDouble());
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
