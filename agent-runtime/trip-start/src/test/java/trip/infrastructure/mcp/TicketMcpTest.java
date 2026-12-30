package trip.infrastructure.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import trip.BizException;
import trip.client.json.Json;
import trip.client.json.TicketMcpJson;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;
import trip.domain.trip.Trip;
import trip.domain.trip.TripChanges;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;
import static trip.client.json.Json.stringify;

@Timeout(30)
class TicketMcpTest {
    private static Map<String, Object> query() {
        return obj("product", "成都体验票", "date", "2027-01-02", "session", "全天", "qty", 3);
    }

    @Test
    void javaChildProcessChecksOnlySelectedTripFields() {
        Trip trip = Trip.empty().update(new TripChanges("成都",LocalDate.of(2027,1,2),3,3,6000,"城市体验票",1));
        TicketQuery selected = TicketQuery.from(trip);
        assertEquals(4, fields(selected).size());
        assertEquals(new TicketAvailability("成都 · 城市体验票", LocalDate.of(2027, 1, 2),
                "全天", 3, true, 100, false), TicketMcp.check(selected));
        TicketQuery weekend = Json.read(stringify(query()), TicketQuery.class);
        Map<String, Object> expected = query();
        expected.putAll(obj("available", true, "reserved", false, "unit_cny", 100));
        assertEquals(expected, fields(TicketMcp.check(weekend)));
        TicketQuery weekday = new TicketQuery("成都体验票", LocalDate.of(2027, 1, 1), "09:15", 3);
        assertEquals(100, TicketMcp.check(weekday).getUnitCny());
        TicketQuery soldOut = new TicketQuery("杭州 · 热门特展", LocalDate.of(2027,4,17), "全天", 2);
        assertFalse(TicketMcp.check(soldOut).isAvailable());
        Map<String, Object> invalid = query();
        invalid.put("qty", true);
        assertThrows(BizException.class, () -> Json.read(stringify(invalid), TicketQuery.class));
    }

    @Test
    void stdioProtocolRequiresHandshakeAndExposesOnlyReadOnlyTicketQuery() {
        TicketMcp server = new TicketMcp();
        assertEquals(-32700, at(object(server.receive("{")), "/error/code"));
        Map<String, Object> list = obj("jsonrpc", "2.0", "id", 2, "method", "tools/list");
        assertEquals(-32002, at(object(server.receive(stringify(list))), "/error/code"));
        Map<String, Object> init = obj("jsonrpc", "2.0", "id", 1, "method", "initialize",
                "params", obj("protocolVersion", "2025-11-25", "capabilities", obj(),
                        "clientInfo", obj("name", "test", "version", "1.0")));
        Map<String, Object> hello = object(server.receive(stringify(init)));
        assertEquals("2025-11-25", at(hello, "/result/protocolVersion"));
        assertInstanceOf(Map.class, at(hello, "/result/capabilities/tools"));
        assertEquals(-32002, at(object(server.receive(stringify(list))), "/error/code"));
        assertNull(server.receive(stringify(obj("jsonrpc", "2.0", "method", "notifications/initialized"))));
        List<Object> tools = list(at(object(server.receive(stringify(list))), "/result/tools"));
        assertEquals(1, tools.size());
        assertEquals("check_tickets", at(tools, "/0/name"));
        assertEquals(true, at(tools, "/0/annotations/readOnlyHint"));
        assertEquals(array("product", "date", "session", "qty"), at(tools, "/0/inputSchema/required"));

        Map<String, Object> args = query();
        Map<String, Object> params = obj("name", "check_tickets", "arguments", args);
        Map<String, Object> call = obj("jsonrpc", "2.0", "id", "turn-3", "method", "tools/call", "params", params);
        Map<String, Object> reply = object(server.receive(stringify(call)));
        assertEquals("turn-3", reply.get("id"));
        assertEquals(at(reply, "/result/structuredContent"), object(text(at(reply, "/result/content/0/text"))));
        assertEquals(false, at(reply, "/result/isError"));
        for (Object badQty : array(0, true, 1.5, "2")) {
            args.put("qty", badQty);
            assertEquals(true, at(object(server.receive(stringify(call))), "/result/isError"));
        }
        args.put("qty", 1);
        args.put("approved", true);
        assertEquals(true, at(object(server.receive(stringify(call))), "/result/isError"));
        params.put("name", "book");
        assertEquals(-32602, at(object(server.receive(stringify(call))), "/error/code"));
        call.put("method", "book");
        assertEquals(-32601, at(object(server.receive(stringify(call))), "/error/code"));
    }

    @Test
    void notificationsOmitTheIdButExplicitNullIsInvalid() {
        TicketMcp server = new TicketMcp();
        assertNull(server.receive(TicketMcpJson.initialized()));
        String invalid = server.receive("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"notifications/initialized\"}");
        assertEquals(-32600, at(object(invalid), "/error/code"));
        assertNull(at(object(invalid), "/id"));

        String id = "123456789012345678901234567890";
        String numeric = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/list\"}";
        assertEquals(new java.math.BigInteger(id), object(server.receive(numeric)).get("id"));
        String text = numeric.replace(id, "\"" + id + "\"");
        assertEquals(id, object(server.receive(text)).get("id"));
    }

    @Test
    void responseMustMatchTheExpectedNumericIdAndContainNoError() {
        TicketMcp server = new TicketMcp();
        String init = TicketMcpJson.initialize(1);
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-11-25\","
                + "\"capabilities\":{},\"clientInfo\":{\"name\":\"trip-agent\",\"version\":\"1.0\"}}}", init);
        String hello = server.receive(init);
        TicketMcpJson.verifyHandshake(hello, 1);
        assertThrows(BizException.class, () -> TicketMcpJson.verifyHandshake(hello, 2));
        String wrongId = hello.replace("\"id\":1", "\"id\":\"1\"");
        assertThrows(BizException.class, () -> TicketMcpJson.verifyHandshake(wrongId, 1));
        String withError = hello.replace("\"result\":", "\"error\":null,\"result\":");
        assertThrows(BizException.class, () -> TicketMcpJson.verifyHandshake(withError, 1));
    }
}
