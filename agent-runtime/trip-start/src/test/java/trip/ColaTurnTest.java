package trip;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import trip.client.dto.*;
import trip.domain.booking.OrderStatus;
import trip.domain.hotel.HotelTier;
import trip.infrastructure.persistence.SessionStore;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 模型决策来自固定脚本，工具、路由、试算、审批和 SQLite 全部走真实实现。
 */
class ColaTurnTest {
    @TempDir Path dir;

    @Test void hangzhouThreeDaysAcrossEighteenTurns() throws Exception {
        List<HangzhouRecording.Turn> turns = HangzhouRecording.turns();
        assertEquals(18, turns.size());
        Path file = dir.resolve("hangzhou.db");
        SessionStore store = OfflineBeans.store(file);
        ChatSession session = store.create();
        String firstQuote = null;
        for (int n=1; n<=turns.size(); n++) {
            HangzhouRecording.Turn turn = turns.get(n-1);
            AgentResult result = TeachingScenario.play(session.getSnapshot(), turn);
            if (turn.getApproved()==null) assertEquals(turn.getRoute(),result.getSteps().get(0).getResult(),"T"+n);
            else assertTrue(result.getSteps().isEmpty());
            session = store.commit(session.next(turn.getText(),n,n+0.1,result));
            store = OfflineBeans.store(file);
            session = store.get(session.getId());
            assertEquals(n,session.getVersion());
            assertEquals(n*2,session.getMessages().size());
            AgentSnapshot.State s = session.getSnapshot().getState();
            String reply = result.getReply();
            switch (n) {
                case 1: assertEquals("茶文化",s.getSummary().getMemory().getFacts().get(0).getValue()); break;
                case 2: assertEquals(2,s.getSummary().getMemory().getFacts().size()); break;
                case 3:
                    assertTrue(reply.contains("920") && reply.contains("超预算 120"), reply);
                    assertEquals(640,s.getPlan().getTotalCny());
                    assertEquals(HotelTier.ECONOMY,s.getPlan().getHotelTier());
                    assertTrue(s.getTicket().isAvailable());
                    assertFalse(s.getTicket().isReserved());
                    assertEquals(3,s.getTrip().getSchedule().size());
                    break;
                case 4: assertTrue(reply.contains("龙井村")); break;
                case 5:
                    assertEquals("龙井虾仁",s.getRestaurants().get(0).getSpecialty());
                    assertEquals(640,s.getPlan().getTotalCny());
                    assertEquals(TeachingScenario.trip().getSchedule(), s.getTrip().getSchedule());
                    break;
                case 6: assertTrue(reply.contains("东坡肉")); break;
                case 7: assertTrue(reply.contains("未锁票")); break;
                case 8: assertTrue(reply.contains("剩余 160")); break;
                case 9: assertTrue(reply.contains("剩余 360")); break;
                case 10: assertEquals(920,s.getPlan().getTotalCny()); break;
                case 11: assertEquals("素食", s.getSummary().getMemory().getFacts().get(1).getValue()); break;
                case 12:
                    assertTrue(reply.contains("龙井豆腐"));
                    assertEquals(920,s.getPlan().getTotalCny());
                    break;
                case 13:
                    assertFalse(s.getSummary().getMemory().getFacts().get(1).isActive());
                    /*
                     * 旧口味已被更新和撤销，摘要不得重新从原消息提取另一条同义偏好。
                     */
                    assertTrue(s.getMessages().get(2).isSkipMemory());
                    assertTrue(s.getMessages().get(20).isSkipMemory());
                    assertTrue(s.getMessages().get(24).isSkipMemory());
                    break;
                case 14:
                    assertEquals("文化馆", s.getTrip().getTicketName());
                    assertTrue(s.getTicket().isAvailable());
                    assertEquals(920, s.getPlan().getTotalCny());
                    assertTrue(result.getSteps().stream().anyMatch(step -> "余票不足".equals(step.getResult())));
                    break;
                case 15: firstQuote=session.getSnapshot().getPending().getQuoteId(); break;
                case 16: assertEquals(OrderStatus.DECLINED, s.getOrder().getStatus()); break;
                case 17: assertNotEquals(firstQuote,session.getSnapshot().getPending().getQuoteId()); break;
                case 18:
                    assertEquals(OrderStatus.CONFIRMED,s.getOrder().getStatus());
                    assertEquals(920,s.getOrder().getTotalCny());
                    assertNull(session.getSnapshot().getPending());
                    break;
            }
        }
    }
}
