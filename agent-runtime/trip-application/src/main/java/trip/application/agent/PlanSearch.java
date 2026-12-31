package trip.application.agent;

import lombok.Getter;
import lombok.Value;
import trip.BizException;
import trip.domain.hotel.*;
import trip.domain.planning.TripEvaluation;
import trip.domain.trip.*;
import java.util.*;

/**
 * 本轮查到的候选和实际试算结果。只允许使用已查证的景点和住宿档次。
 */
public final class PlanSearch {
    @Getter
    private List<Attraction> attractions = List.of();

    @Getter
    private List<HotelOffer> hotels = List.of();

    /**
     * 按实际试算顺序保留同一行程版本的方案，包括超预算方案。
     */
    private List<TripEvaluation> trials = new ArrayList<>();

    /**
     * 下一次规划要补齐的要求，模型成功响应后清除。
     */
    @Getter
    private String feedback;

    /**
     * 本轮是否已给过补查机会。消费反馈后仍保留，防止反复要求模型纠正。
     */
    private boolean corrected;

    public void hotels(List<HotelOffer> values) { hotels = List.copyOf(values); }
    public void attractions(List<Attraction> values) { attractions = List.copyOf(values); }

    /**
     * 初排需要已查询的景点，已有行程只改住宿时可沿用日程。过夜行程必须有酒店候选。
     * 这里只回答是否存在可行的试算动作，具体改动仍在工具执行时逐项校验。
     */
    boolean readyForEvaluation(Trip trip) {
        boolean scheduleReady = !trip.getSchedule().isEmpty() || !attractions.isEmpty();
        boolean lodgingReady = trip.getNights() == 0 || !hotels.isEmpty();
        return scheduleReady && lodgingReady;
    }

    public boolean hasHotel(HotelTier tier) { return hotels.stream().anyMatch(h -> h.getHotelTier() == tier); }

    public boolean hasAttraction(String name, boolean paid) {
        return attractions.stream().anyMatch(a -> a.getName().equals(name) && a.isTicketRequired()==paid);
    }

    /**
     * 逐日核对景点。除行程指定的门票项目外，只能安排已查询的免费景点。
     */
    public void verifyAttractions(Trip trip) {
        if (attractions.isEmpty()) throw new BizException("请先查询景点。");
        for (DayPlan day : trip.getSchedule()) {
            for (String name : day.getAttractions()) {
                if (!name.equals(trip.getTicketName()) && !hasAttraction(name, false))
                    throw new BizException("请选择已查询的免费景点或本次门票项目：" + name);
            }
        }
    }

    public List<TripEvaluation> getTrials() { return Collections.unmodifiableList(trials); }

    public boolean tried(HotelTier tier) { return trials.stream().anyMatch(t -> t.getHotelTier()==tier); }

    /**
     * 按行程版本淘汰旧试算，同一版本的不同方案可留待交付时比较。
     */
    public void observeTrial(Trip trip, TripEvaluation result) {
        if (result.getVersion() != trip.getVersion()) throw new BizException("行程版本已变化。");
        /*
         * 日程改变后，旧日程的试算不能直接成交。
         */
        trials.removeIf(t -> t.getVersion()!=trip.getVersion());
        if (!trials.contains(result)) trials.add(result);
    }

    /**
     * 按试算顺序选取首个可行且版本匹配的方案。没有命中时保留当前状态。
     */
    public void select(AgentContext state) {
        for (TripEvaluation trial : trials) {
            if (trial.isFeasible() && trial.getVersion()==state.getTrip().getVersion()) {
                state.evaluate(state.getTrip(), trial.getHotelTier());
                return;
            }
        }
    }

    /**
     * 只在确有缺失且本轮尚未纠正过时记录反馈，供下一次规划读取。
     */
    boolean requestCorrection(String issue) {
        if (issue == null || corrected) return false;
        corrected = true;
        feedback = issue;
        return true;
    }

    void consumeFeedback() { feedback = null; }

    /**
     * 恢复时同时保留查询依据和纠正次数，避免因中断重新获得补查机会。
     */
    @Value
    public static class Image {
        private List<Attraction> attractions;
        private List<HotelOffer> hotels;
        private List<TripEvaluation> trials;
        private String feedback;
        private boolean corrected;
    }

    Image getImage() { return new Image(attractions, hotels, List.copyOf(trials), feedback, corrected); }

    void restore(Image image) {
        attractions(image.getAttractions());
        hotels(image.getHotels());
        trials = new ArrayList<>(image.getTrials());
        feedback = image.getFeedback();
        corrected = image.isCorrected();
    }
}
