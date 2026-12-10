package com.app.silhouette.matching;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.*;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.app.silhouette.blind.BlindService;

// 이상형 매칭: 신청·상태 확인은 대기열만 다루고, 짝짓기는 일괄 매칭(matchWaiting)이 함 (DB 없이 가짜로 대체)
class IdealMatchingServiceTest {
    IdealMatchingDAO dao; IdealMatchingService service; IdealTicketService tickets; TransactionTemplate tx; BlindService blind;
    SimpMessagingTemplate ws;

    @BeforeEach void setUp() {
        dao = mock(IdealMatchingDAO.class);
        tickets = mock(IdealTicketService.class);
        tx = mock(TransactionTemplate.class);
        blind = mock(BlindService.class);
        ws = mock(SimpMessagingTemplate.class);
        service = new IdealMatchingService(dao, tx, tickets, blind, ws);
        service.random = new Random(1);
        when(dao.selectScoreConfig()).thenReturn(new IdealScoreConfig());
        when(tickets.summary(anyInt())).thenReturn(new IdealTicketDTO(3, 0, 0));   // 기본: 무료 3회 남음
        when(dao.selectMemberSeqByLoginId("a")).thenReturn(1);
        when(dao.countProfile(1)).thenReturn(1);
    }

    @Test void startOnlyRegistersQueue() {
        when(dao.selectQueueStatus(1)).thenReturn(null);
        assertEquals("WAITING", service.start("a").getStatus());
        verify(dao).insertQueue(1);
        verify(dao, never()).selectBatchWaiters();          // 신청 때는 후보를 찾지 않음 (스케줄러가 함)
    }

    @Test void statusWhileWaitingOnlyReadsQueue() {
        when(dao.selectQueueStatus(1)).thenReturn("WAITING");
        assertEquals("WAITING", service.status("a").getStatus());
        verify(dao, times(1)).selectQueueStatus(1);          // PK 조회 1번
        verify(dao, never()).selectBatchWaiters();           // 예전에는 여기서 후보 조회 쿼리를 실행했음
        verifyNoInteractions(tx);
    }

    @Test void statusWhenMatchedReturnsRoomAndClearsQueue() {
        when(dao.selectQueueStatus(1)).thenReturn("MATCHED");
        IdealMatchingDTO m = new IdealMatchingDTO();
        m.setIdealMatchingSeq(10); m.setMemberSeq1(2); m.setMemberSeq2(1); m.setChatRoomSeq(20); m.setScore(88.0);
        when(dao.selectLatestMatching(1)).thenReturn(m);

        IdealMatchResultDTO r = service.status("a");
        assertEquals("MATCHED", r.getStatus());
        assertEquals(20, r.getChatRoomSeq());
        assertEquals(2, r.getPartnerSeq());
        verify(dao).deleteMyQueue(1);
    }

    // ----- 나간 대기자 정리 -----
    long now = 1_000_000L;

    @Test void staleWaitingIsRemovedAfterNoPolling() {
        service.clock = () -> now;
        when(dao.selectQueueStatus(1)).thenReturn("WAITING");
        service.status("a");                                   // 마지막 확인
        when(dao.selectWaitingMembers()).thenReturn(List.of(1));

        now += IdealMatchingService.STALE_MILLIS - 1000;       // 아직 기준 안 넘음
        service.removeStaleWaiting();
        verify(dao, never()).deleteWaitingQueue(1);

        now += 2000;                                           // 기준 넘김
        service.removeStaleWaiting();
        verify(dao).deleteWaitingQueue(1);
    }

    @Test void pollingKeepsWaiting() {
        service.clock = () -> now;
        when(dao.selectQueueStatus(1)).thenReturn("WAITING");
        when(dao.selectWaitingMembers()).thenReturn(List.of(1));
        for (int i = 0; i < 9; i++) {                          // 20초마다 확인 × 3분
            now += 20_000;
            service.status("a");
            service.removeStaleWaiting();
        }
        verify(dao, never()).deleteWaitingQueue(1);
    }

    @Test void unknownWaitingStartsTimerFirst() {                // 서버 재시작 직후: 바로 지우지 않음
        service.clock = () -> now;
        when(dao.selectWaitingMembers()).thenReturn(List.of(2));
        service.removeStaleWaiting();
        verify(dao, never()).deleteWaitingQueue(2);
        now += IdealMatchingService.STALE_MILLIS + 1;
        service.removeStaleWaiting();
        verify(dao).deleteWaitingQueue(2);
    }

    @Test void statusWhenNotQueuedIsIdle() {
        when(dao.selectQueueStatus(1)).thenReturn(null);
        assertEquals("IDLE", service.status("a").getStatus());
    }

    // ----- 매칭권 -----

    // tx.execute가 실제로 콜백을 실행하도록 (DB 없이 confirm 흐름 확인)
    TransactionStatus txStatus;
    @SuppressWarnings("unchecked")
    void runTx() {
        txStatus = mock(TransactionStatus.class);
        when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback<Object>) inv.getArgument(0)).doInTransaction(txStatus));
    }

    // 남(1, user1) · 여(2, user2) 둘이 대기 중, 이상형 미입력 → 100점끼리 짝지어짐
    IdealWaiterDTO waiter(int seq, String gender) {
        IdealWaiterDTO w = new IdealWaiterDTO();
        w.setMemberSeq(seq); w.setLoginId("user" + seq); w.setGender(gender); w.setAge(30); w.setWaitedSec(0L);
        return w;
    }

    void twoWaiters() {
        when(dao.selectBatchWaiters()).thenReturn(List.of(waiter(1, "M"), waiter(2, "F")));
        when(dao.selectBatchExcludedPairs()).thenReturn(List.of());
    }

    @Test void batchMatchConsumesTicketsCreatesRoomAndNotifiesBoth() {
        runTx();
        twoWaiters();
        IdealTicketDTO t1 = new IdealTicketDTO(3, 1, 0);
        IdealTicketDTO t2 = new IdealTicketDTO(3, 3, 5);
        when(tickets.summary(1)).thenReturn(t1);
        when(tickets.summary(2)).thenReturn(t2);
        when(dao.updateQueueMatched(1, 2)).thenReturn(2);
        doAnswer(inv -> { ((IdealMatchingDTO) inv.getArgument(0)).setChatRoomSeq(20); return 1; })
            .when(dao).insertChatRoom(any());

        IdealMatchingService.BatchResult r = service.matchWaiting();

        assertEquals(1, r.matched());
        verify(tickets).lock(1);
        verify(tickets).lock(2);
        verify(tickets).consume(1, t1);
        verify(tickets).consume(2, t2);
        verify(dao).insertMatching(argThat(d -> d.getScore() == 100.0));
        Map<String, Object> body = Map.of("matchType", "IDEAL", "status", "MATCHED", "chatRoomSeq", 20);
        verify(ws).convertAndSend("/sub/user/user1/match", (Object) body);
        verify(ws).convertAndSend("/sub/user/user2/match", (Object) body);
        verify(dao, never()).deleteMyQueue(anyInt());         // 두 사람 모두 MATCHED로 남겨 상태 확인 때 받아감
    }

    @Test void batchWithOneWaiterDoesNothing() {
        when(dao.selectBatchWaiters()).thenReturn(List.of(waiter(1, "M")));
        assertEquals(0, service.matchWaiting().matched());
        verify(dao, never()).selectBatchExcludedPairs();
        verifyNoInteractions(tx);
    }

    @Test void excludedPairIsNotMatched() {
        when(dao.selectBatchWaiters()).thenReturn(List.of(waiter(1, "M"), waiter(2, "F")));
        when(dao.selectBatchExcludedPairs()).thenReturn(List.of(IdealPairMatcher.key(2, 1)));   // 차단·친구 등
        assertEquals(0, service.matchWaiting().matched());
        verifyNoInteractions(tx);
    }

    @Test void memberWithoutTicketIsRemovedAndNotified() {
        runTx();
        twoWaiters();
        when(tickets.summary(1)).thenReturn(new IdealTicketDTO(3, 3, 0));   // 1번만 매칭권 없음
        when(dao.updateQueueMatched(1, 2)).thenReturn(2);
        when(dao.deleteWaitingQueue(1)).thenReturn(1);

        assertEquals(0, service.matchWaiting().matched());
        verify(txStatus).setRollbackOnly();
        verify(dao).deleteWaitingQueue(1);
        verify(dao, never()).deleteWaitingQueue(2);           // 상대는 다음 주기에 다른 사람과
        verify(dao, never()).insertMatching(any());
        verify(ws).convertAndSend(eq("/sub/user/user1/match"), (Object) argThat(b -> ((Map<?, ?>) b).get("status").equals("NO_TICKET")));
        verify(ws, never()).convertAndSend(eq("/sub/user/user2/match"), any(Object.class));
    }

    @Test void cancelledInBetweenIsSkipped() {
        runTx();
        twoWaiters();
        when(dao.updateQueueMatched(1, 2)).thenReturn(1);     // 조회 뒤 한 사람이 취소함
        assertEquals(0, service.matchWaiting().matched());
        verify(txStatus).setRollbackOnly();
        verify(dao, never()).insertMatching(any());
        verifyNoInteractions(ws);
    }

    @Test void lockFailureLeavesBothWaitingForNextRound() {
        twoWaiters();
        when(tx.execute(any())).thenThrow(new CannotAcquireLockException("ORA-00060"));
        assertEquals(0, service.matchWaiting().matched());     // 예외가 스케줄러 밖으로 나가지 않음
        verify(dao, never()).deleteWaitingQueue(anyInt());
        verifyNoInteractions(ws);
    }

    // ----- 블라인드 매칭과 동시 진행 막기 -----

    @Test void startWhileBlindWaitingIsRejected() {
        when(dao.selectQueueStatus(1)).thenReturn(null);
        when(blind.isWaiting(1)).thenReturn(true);
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> service.start("a"));
        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        verify(dao, never()).insertQueue(anyInt());
    }

    @Test void blindJoinedRightAfterRegisterUndoesIdealQueue() {
        when(dao.selectQueueStatus(1)).thenReturn(null);
        when(blind.isWaiting(1)).thenReturn(false, true);   // 등록 직후 블라인드 대기에 들어감
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> service.start("a"));
        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        verify(dao).insertQueue(1);
        verify(dao).deleteWaitingQueue(1);
    }
}
