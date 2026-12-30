package trip;

import org.junit.jupiter.api.Test;
import trip.application.agent.AgentContext;
import trip.application.intent.IntentProposal;
import trip.application.intent.IntentValidator;
import trip.client.json.Json;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.json;
import static trip.Wire.obj;

class ChangeAuthorizationTest {
    private void deny(String text,String raw) {
        AgentContext c=OfflineBeans.context(TeachingScenario.planned(),e->{});
        assertThrows(BizException.class,()->new IntentValidator().validate(Json.read(raw, IntentProposal.class),c,text));
        assertEquals(800,c.getTrip().getBudget());
    }
    private Map<String,Object> grant(String field, String source, String value) {
        return obj("field",field, "effect","ALLOW", "value",value, "source",source);
    }

    @Test void acceptsNormalizedCountsWithoutChineseKeywords() {
        for (String text : List.of("Make that a party of four", "这趟我们仨再捎上小周", "四名同行者")) {
            AgentContext state = OfflineBeans.context(TeachingScenario.planned(), e -> {});
            String raw = json(obj("type","MODIFY_TRIP", "changes",obj("qty",4),
                    "evidence",List.of(grant("QTY",text,"4"))));
            assertEquals(4,new IntentValidator().validate(Json.read(raw,IntentProposal.class),state,text)
                    .getCandidate().getQty());
            assertEquals(2,state.getTrip().getQty());
        }
    }

    @Test void rejectsInvalidSourcesValuesOrAdditionalWrites() {
        String text = "这次三位，费用照旧";
        Map<String,Object> qty = grant("QTY","这次三位","3");
        for (List<?> evidence : List.of(List.of(qty,qty), List.of(grant("QTY","这次四位","3")),
                List.of(grant("QTY","这次三位","4")),List.of(grant("QTY","三位","3")))) {
            deny(text,json(obj("type","MODIFY_TRIP","changes",obj("qty",3),"evidence",evidence)));
        }
        deny(text,json(obj("type","MODIFY_TRIP", "changes",obj("qty",3,"budget",300),
                "evidence",List.of(qty, obj("field","BUDGET","effect","KEEP","source","费用照旧")))));
        deny(text,json(obj("type","MODIFY_TRIP","changes",obj("destination","厦门"),
                "evidence",List.of(grant("DESTINATION",text,"厦门")))));
    }

    @Test void cannotClipANegationOrOverrideKeep() {
        for (String text : List.of("不要报价", "不要 “报价”", "我没说过「报价」"))
            deny(text,json(obj("type","PREVIEW_QUOTE","evidence",List.of(grant("QUOTE","报价",null)))));
        deny("不要报价",json(obj("type","PREVIEW_QUOTE","evidence",List.of(
                obj("field","QUOTE","effect","DENY","source","不要报价")))));
        deny("住宿维持原样",json(obj("type","OPTIMIZE_TRIP","alternatives",List.of("HOTEL_TIER"),
                "evidence",List.of(grant("CHANGE_HOTEL","住宿维持原样",null),
                        obj("field","HOTEL_TIER","effect","KEEP","source","住宿维持原样")))));
    }

    @Test void keepOnlyAllowsTheCurrentHotelTier() {
        String text = "住宿照旧";
        Map<String,Object> request = obj("type","MODIFY_TRIP", "hotel_tier","economy",
                "evidence", List.of(obj("field","HOTEL_TIER","effect","KEEP","source",text)));
        AgentContext state = OfflineBeans.context(TeachingScenario.planned(), e -> {});
        new IntentValidator().validate(Json.read(json(request),IntentProposal.class),state,text);
        request.put("hotel_tier","comfort");
        deny(text,json(request));
    }

    @Test void planningFromScratchIsDifferentFromReplacingAnExistingSchedule() {
        String text = "首次安排每日游览";
        Map<String,Object> request = obj("type","CREATE_TRIP","evidence",List.of(grant("SCHEDULE",text,null)));
        AgentContext empty = OfflineBeans.context(trip.client.dto.AgentSnapshot.empty(),e -> {});
        new IntentValidator().validate(Json.read(json(request),IntentProposal.class),empty,text);
        request.put("alternatives",List.of("SCHEDULE"));
        deny(text,json(request));
    }

    @Test void keepingTheScheduleAllowsAHotelChangeButNeverReplanning() {
        String text = "改住舒适型，其他行程照旧";
        Map<String,Object> keep = obj("field","SCHEDULE","effect","KEEP","source","其他行程照旧");
        Map<String,Object> hotel = grant("HOTEL_TIER","改住舒适型","comfort");
        Map<String,Object> request = obj("type","MODIFY_TRIP", "hotel_tier","comfort",
                "evidence",List.of(hotel,keep));
        AgentContext state = OfflineBeans.context(TeachingScenario.planned(),e -> {});
        new IntentValidator().validate(Json.read(json(request),IntentProposal.class),state,text);
        request.put("alternatives",List.of("SCHEDULE"));
        request.put("evidence",List.of(hotel,keep,grant("CHANGE_SCHEDULE",text,null)));
        deny(text,json(request));
        request.put("evidence",List.of(hotel,grant("SCHEDULE",text,null)));
        deny(text,json(request));
    }

    @Test void quantityCannotAuthorizeBudget() {
        deny("改成3人，预算不变","{\"type\":\"MODIFY_TRIP\",\"changes\":{\"qty\":3,\"budget\":3}}");
    }
    @Test void noAccidentalQuote() {
        deny("不要报价","{\"type\":\"PREVIEW_QUOTE\"}");
        deny("确认","{\"type\":\"PREVIEW_QUOTE\"}");
    }
    @Test void queryCannotWrite() {
        deny("预算还剩多少钱","{\"type\":\"QUERY\",\"changes\":{\"budget\":900}}");
    }
    @Test void requireEvidenceForEachSensitiveField() {
        for(String field:new String[]{"\"qty\":3","\"days\":4","\"budget\":1","\"destination\":\"成都\"",
                "\"ticket_name\":\"特展2\"","\"start_date\":\"2028-01-02\""})
            deny("更新行程","{\"type\":\"MODIFY_TRIP\",\"changes\":{"+field+"}}");
    }
    @Test void cannotExpandGrantedScope() {
        deny("不换酒店","{\"type\":\"OPTIMIZE_TRIP\",\"alternatives\":[\"HOTEL_TIER\"]}");
        deny("住宿不变","{\"type\":\"OPTIMIZE_TRIP\",\"alternatives\":[\"SCHEDULE\"]}");
    }

    @Test void foodRequestCannotChangeTrip() {
        deny("改成3人，推荐特色饭店","{\"type\":\"RECOMMEND_FOOD\",\"changes\":{\"qty\":3}}");
        deny("在成都吃什么","{\"type\":\"RECOMMEND_FOOD\",\"changes\":{\"destination\":\"成都\"}}");
    }
    @Test void explicitNegativeIsNotAuthorization() {
        deny("不要换舒适型","{\"type\":\"MODIFY_TRIP\",\"hotel_tier\":\"comfort\"}");
        deny("没有票也不换景点","{\"type\":\"OPTIMIZE_TRIP\",\"alternatives\":[\"TICKET\"]}");
    }
}
