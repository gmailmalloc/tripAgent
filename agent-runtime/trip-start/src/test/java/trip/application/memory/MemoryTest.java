package trip.application.memory;

import org.junit.jupiter.api.Test;
import trip.BizException;
import trip.client.dto.AgentSnapshot;
import trip.domain.conversation.ChatSession.Summary;
import trip.domain.memory.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static trip.domain.memory.MemoryOperation.Action.*;

class MemoryTest {
    static final String LIKE="我喜欢茶文化";
    static AgentSnapshot oldRows() {
        List<AgentSnapshot.HistoryMessage> rows=new ArrayList<>();
        for (int n=0;n<8;n++) {
            rows.add(new AgentSnapshot.HistoryMessage("human",n==0?LIKE:"第"+n+"个问题"));
            rows.add(new AgentSnapshot.HistoryMessage("ai","回答"));
        }
        return new AgentSnapshot(new AgentSnapshot.State(null,null,null,null,rows),null);
    }
    private MemorySnapshot apply(MemorySnapshot base,String text, int n,MemoryOperation... ops) {
        return new Summary(0, base, false, 0).proposePreferences(new MemoryPatch(List.of(ops)), text, n);
    }
    private MemoryOperation add() {
        return new MemoryOperation(ADD,"我","兴趣","茶文化",null,null,LIKE,null);
    }
    @Test void addUpdateDeleteKeepIdentityAndEvidence() {
        MemorySnapshot first=apply(MemorySnapshot.EMPTY,LIKE,1,add());
        String id=first.getFacts().get(0).getId();
        MemoryOperation edit=new MemoryOperation(UPDATE,null,null,"建筑",id,1,"改成建筑",null);
        MemorySnapshot next=apply(first,"改成建筑",3,edit);
        assertEquals("茶文化",first.getFacts().get(0).getValue());
        assertEquals("建筑",next.getFacts().get(0).getValue());
        assertEquals("改成建筑",next.getFacts().get(0).getEvidence());
        MemoryOperation del=new MemoryOperation(DELETE,null,null,null,id,2,"忘掉",null);
        MemorySnapshot removed=apply(next,"忘掉",5,del);
        assertFalse(removed.getFacts().get(0).isActive());
        assertTrue(MemoryContextProjector.project(removed,1000,String::length).isEmpty());
        assertSame(removed,new Summary(0, removed, false, 0).consolidatePreferences(new MemoryPatch(List.of(add())), Map.of(1,LIKE)));
    }
    @Test void staleVersionCannotPartiallyOverwrite() {
        MemorySnapshot first=apply(MemorySnapshot.EMPTY,LIKE,1,add());
        MemoryOperation op=new MemoryOperation(UPDATE,null,null,"建筑",first.getFacts().get(0).getId(),1,"建筑",null);
        assertThrows(BizException.class,()->apply(first,"建筑",2,op,op));
        assertEquals(1,first.getVersion());
        assertSame(first,apply(first,LIKE,3,add()));
    }
    @Test void refusesInventedEvidenceAndUnknownSources() {
        assertThrows(BizException.class,()->apply(MemorySnapshot.EMPTY,"你好",1,add()));
        assertThrows(BizException.class,()->new Summary(0, MemorySnapshot.EMPTY, false, 0).consolidatePreferences(
                new MemoryPatch(List.of(add())), Map.of(1,LIKE,3,"你好")));
        assertThrows(BizException.class,()->apply(MemorySnapshot.EMPTY,"删除",1,
                new MemoryOperation(DELETE,null,null,null,"unknown",1,"删除",null)));
    }
}
