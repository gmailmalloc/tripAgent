package trip;

import dev.langchain4j.data.message.AiMessage;
import lombok.Value;
import trip.application.graph.ActionData;
import trip.client.json.Json;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * 杭州教学脚本（离线模拟模型）。工具参数保留原文，回放时由实际工具校验。
 */
final class HangzhouRecording {
    private HangzhouRecording() {}

    static List<Turn> turns() throws IOException {
        return Arrays.asList(Json.read(resource("/cola-hangzhou.json"), Turn[].class));
    }

    static String resource(String name) throws IOException {
        try (InputStream in = Objects.requireNonNull(HangzhouRecording.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), UTF_8);
        }
    }

    @Value
    static class Turn {
        private String text;
        private String route;
        private Boolean approved;
        private List<Step> steps;

        String firstTrialArguments() {
            return steps.stream().flatMap(step -> step.getCalls().stream())
                    .filter(call -> "evaluate_itinerary".equals(call.getName()))
                    .findFirst().orElseThrow().getArguments();
        }
    }

    @Value
    static class Step {
        private String stage;
        private List<ActionData.Call> calls;
        private String text;

        AiMessage answer() {
            return new ActionData(calls.isEmpty() ? text : null, calls).getMessage();
        }
    }
}
