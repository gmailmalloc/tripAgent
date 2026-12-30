package trip.application.agent;

import lombok.Getter;
import lombok.Value;
import java.util.*;

/**
 * 批次中出现新结果才算进展。重复请求、重复错误不会延长执行。
 */
public final class ProgressTracker {
    /**
     * 用工具名和回执内容识别重复结果，同一工具返回新内容仍算进展。
     */
    private final Set<String> observations = new LinkedHashSet<>();

    /**
     * 连续没有产生新结果的批次数，达到阈值后停止规划。
     */
    @Getter
    private int stagnant;

    /**
     * 当前这一次调用是否复用了缓存，每次开始调用前重置。
     */
    @Getter
    private boolean cacheHit;

    /**
     * 本批只要出现过一个新结果，后续重复回执就不会抵消进展。
     */
    private boolean changed;

    public void startCall() { cacheHit = false; }
    public void reused() { cacheHit = true; }

    public void observe(String tool, String observation) {
        changed |= observations.add(tool + "/" + observation);
    }

    /**
     * 一批只结算一次，有进展就清零，否则累计一次停滞。
     */
    void finishBatch() {
        stagnant = changed ? 0 : stagnant + 1;
        changed = false;
    }

    @Value
    public static class Image {
        private Set<String> observations;
        private int stagnant;
    }
    Image getImage() { return new Image(Set.copyOf(observations), stagnant); }

    void restore(Image image) {
        observations.clear();
        observations.addAll(image.getObservations());
        stagnant = image.getStagnant();
    }
}
