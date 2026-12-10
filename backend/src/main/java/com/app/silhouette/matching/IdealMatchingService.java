package com.app.silhouette.matching;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.app.silhouette.blind.BlindService;

/*
 * 이상형 매칭
 *  - 신청하면 대기열(MATCH_QUEUE)에 WAITING으로 등록만 한다
 *  - 스케줄러가 5초마다 대기자 전체를 한 번에 짝짓는다 (matchWaiting)
 *      DB는 대기자·제외 관계 조회 2번만 하고, 점수 계산과 짝짓기는 서버 메모리에서 한다
 *  - 성사되면 두 사람에게 WebSocket(/sub/user/{loginId}/match)으로 알린다
 *  - 상태 확인(status)은 대기열 행 1개를 PK로 조회만 한다 (점수 계산 없음)
 *      → 알림을 놓쳤을 때의 확인용 + 화면을 보고 있다는 신호(나간 대기자 정리)로만 쓴다
 */
@Service
public class IdealMatchingService {

    private static final Logger log = LoggerFactory.getLogger(IdealMatchingService.class);

    // 프론트로 가는 WebSocket 알림에서 블라인드 매칭 알림과 구분하는 값
    static final String MATCH_TYPE = "IDEAL";

    private static final String QUEUE_WAITING = "WAITING";
    private static final String QUEUE_MATCHED = "MATCHED";

    // 매칭권이 없어 매칭할 수 없음 (프론트로 가는 상태값)
    static final String NO_TICKET = "NO_TICKET";
    static final String NO_TICKET_MESSAGE =
            "오늘 무료 이상형 매칭(하루 3회)을 모두 사용했어요. 매칭권을 구매하면 계속 이용할 수 있어요.";

    // 이 시간 동안 상태 확인(20초 주기)이 없으면 창을 닫고 나간 대기자로 보고 대기열에서 뺀다
    // 브라우저는 백그라운드 탭의 타이머를 최대 1분에 한 번으로 늦추므로 1분보다 넉넉하게 잡음
    static final long STALE_MILLIS = 90_000;

    private final IdealMatchingDAO dao;
    private final TransactionTemplate tx;
    private final IdealTicketService tickets;
    private final BlindService blindService;
    private final SimpMessagingTemplate messagingTemplate;

    static final String BLIND_BUSY_MESSAGE = "블라인드 매칭 대기 중이에요. 블라인드 매칭을 먼저 취소해 주세요.";

    // 회원별 마지막 상태 확인 시각(ms). 오래 확인이 없는 대기자를 정리하는 데 사용
    private final Map<Integer, Long> lastSeenAt = new ConcurrentHashMap<>();

    // 현재 시각 (테스트에서 시간을 바꿔 끼우기 위해 분리)
    LongSupplier clock = System::currentTimeMillis;

    // 같은 점수인 쌍의 순서를 섞는 데 사용 (테스트에서 고정값으로 바꿔 끼우기 위해 분리)
    Random random = new Random();

    IdealMatchingService(IdealMatchingDAO dao, TransactionTemplate tx, IdealTicketService tickets,
            BlindService blindService, SimpMessagingTemplate messagingTemplate) {
        this.dao = dao;
        this.tx = tx;
        this.tickets = tickets;
        this.blindService = blindService;
        this.messagingTemplate = messagingTemplate;
    }

    // =========================================================
    // 매칭 신청
    // =========================================================
    public IdealMatchResultDTO start(String loginId) {
        int me = getMemberSeq(loginId);

        // 프로필이 있어야 상대가 나를 평가할 수 있음 (이상형은 선택)
        if (dao.countProfile(me) == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "프로필을 먼저 등록해주세요.");
        }

        String queue = dao.selectQueueStatus(me);

        // 대기 중에 다른 사람이 나를 이미 매칭함 → 그 결과로 바로 이동
        if (QUEUE_MATCHED.equals(queue)) {
            return receiveMatched(me);
        }

        // 처음 신청이면 대기열 등록 (WAITING이면 이미 대기 중 → 그대로 대기)
        if (queue == null) {
            // 오늘 무료 횟수도, 구매 매칭권도 없으면 대기열에 넣지 않음 (실제 차감은 매칭 성사 때)
            // 블라인드 매칭 대기 중이면 이상형 매칭을 같이 돌리지 않음
            if (blindService.isWaiting(me)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, BLIND_BUSY_MESSAGE);
            }
            if (!tickets.summary(me).canUse()) {
                throw new ResponseStatusException(HttpStatus.PAYMENT_REQUIRED, NO_TICKET_MESSAGE);
            }
            try {
                dao.insertQueue(me);
            } catch (DuplicateKeyException e) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 매칭이 진행 중이에요.");
            }
            // 등록 후 한 번 더 확인: 위 확인과 등록 사이에 블라인드 대기에 들어간 경우
            // (블라인드 쪽은 대기열 잠금 안에서 이상형 대기열을 확인하므로, 둘 다 통과하는 경우는 없음)
            if (blindService.isWaiting(me)) {
                dao.deleteWaitingQueue(me);
                throw new ResponseStatusException(HttpStatus.CONFLICT, BLIND_BUSY_MESSAGE);
            }
        }
        lastSeenAt.put(me, clock.getAsLong());

        // 후보 탐색은 하지 않음 → 스케줄러가 5초 안에 대기자 전체와 함께 짝지음
        return IdealMatchResultDTO.waiting();
    }

    // =========================================================
    // 일괄 매칭 (IdealMatchingScheduler가 5초마다 호출)
    //  ① 조회 (DB 2번)  : 대기자 + 프로필 + 이상형 / 대기자끼리의 차단·친구·최근 7일 매칭
    //  ② 계산 (메모리)  : 남녀 모든 쌍의 양방향 점수, LEAST(두 사람 기준점) 이상만 남김
    //  ③ 짝짓기 (메모리): 점수 높은 쌍부터, 한 사람이 두 번 뽑히지 않게
    //  ④ 확정 (DB)      : 쌍마다 매칭권 차감 + 매칭 이력 + 채팅방 생성 (한 트랜잭션)
    //  ⑤ 알림 (WebSocket): /sub/user/{loginId}/match
    // 한 곳에서 순서대로 확정하므로, 예전의 교착(ORA-00060) 재시도와
    // "다른 사람이 먼저 데려감" 재시도가 필요 없다
    // =========================================================
    public BatchResult matchWaiting() {
        long t0 = System.nanoTime();
        List<IdealWaiterDTO> waiters = dao.selectBatchWaiters();
        if (waiters.size() < 2) {
            return BatchResult.empty(waiters.size(), System.nanoTime() - t0);
        }
        IdealScoreConfig cfg = dao.selectScoreConfig();
        Set<Long> excluded = new HashSet<>(dao.selectBatchExcludedPairs());
        long t1 = System.nanoTime();

        IdealPairMatcher.Result result = IdealPairMatcher.match(waiters, excluded, cfg, random);
        long t2 = System.nanoTime();

        int matched = 0;
        for (IdealPairMatcher.Pair p : result.pairs()) {
            if (confirmAndNotify(p)) {
                matched++;
            }
        }
        long t3 = System.nanoTime();

        BatchResult br = new BatchResult(waiters.size(), result.passedPairs(), result.pairs().size(), matched,
                t1 - t0, t2 - t1, t3 - t2);
        if (matched > 0) {
            log.info("이상형 일괄 매칭: 대기 {}명, 후보 쌍 {}개, 성사 {}쌍 (조회 {}ms, 계산 {}ms, 확정 {}ms)",
                    br.waiters(), br.candidatePairs(), br.matched(),
                    br.selectNanos() / 1_000_000, br.calcNanos() / 1_000_000, br.confirmNanos() / 1_000_000);
        }
        return br;
    }

    // 일괄 매칭 1회 결과 (로그·측정용)
    public record BatchResult(int waiters, long candidatePairs, int pairs, int matched,
                              long selectNanos, long calcNanos, long confirmNanos) {
        static BatchResult empty(int waiters, long selectNanos) {
            return new BatchResult(waiters, 0, 0, 0, selectNanos, 0, 0);
        }
    }

    // 한 쌍 확정 → 성공하면 두 사람에게 알림. 매칭권이 없는 사람은 대기열에서 빼고 알림
    private boolean confirmAndNotify(IdealPairMatcher.Pair p) {
        int a = p.a().getMemberSeq();
        int b = p.b().getMemberSeq();

        Outcome out;
        try {
            out = tx.execute(status -> confirm(p, status));
        } catch (DataAccessException e) {
            // 결제·환불과 지갑 잠금이 겹치는 등 일시적인 오류 → 두 사람 모두 WAITING 그대로, 다음 주기에 다시
            log.warn("이상형 매칭 확정 실패 ({} - {}): {}", a, b, e.getMessage());
            return false;
        }
        if (out == null) {
            return false;   // 그 사이 한 사람이 취소함 → 남은 사람은 다음 주기에
        }
        if (out.chatRoomSeq() != null) {
            notifyUser(p.a().getLoginId(), Map.of("matchType", MATCH_TYPE, "status", "MATCHED",
                    "chatRoomSeq", out.chatRoomSeq()));
            notifyUser(p.b().getLoginId(), Map.of("matchType", MATCH_TYPE, "status", "MATCHED",
                    "chatRoomSeq", out.chatRoomSeq()));
            return true;
        }
        // 대기 중에 매칭권이 없어짐(환불 등) → 그 사람만 대기 종료, 상대는 다음 주기에 다른 사람과
        if (out.aNoTicket()) {
            endWaitingNoTicket(a, p.a().getLoginId());
        }
        if (out.bNoTicket()) {
            endWaitingNoTicket(b, p.b().getLoginId());
        }
        return false;
    }

    // 확정 결과: 채팅방 번호(성공) 또는 매칭권 없는 사람
    private record Outcome(Integer chatRoomSeq, boolean aNoTicket, boolean bNoTicket) {
    }

    // 매칭 확정 + 채팅방 생성 (하나의 트랜잭션)
    private Outcome confirm(IdealPairMatcher.Pair p, TransactionStatus status) {

        int a = p.a().getMemberSeq();
        int b = p.b().getMemberSeq();

        // 두 사람 모두 WAITING일 때만 성공 → 2건이 아니면(그 사이 취소) 롤백
        if (dao.updateQueueMatched(a, b) != 2) {
            status.setRollbackOnly();
            return null;
        }

        // 매칭권 확인 + 차감 (두 사람 지갑을 번호 순서대로 잠가 결제·환불과의 교착 방지)
        tickets.lock(Math.min(a, b));
        tickets.lock(Math.max(a, b));
        IdealTicketDTO aTicket = tickets.summary(a);
        IdealTicketDTO bTicket = tickets.summary(b);
        if (!aTicket.canUse() || !bTicket.canUse()) {
            status.setRollbackOnly();
            return new Outcome(null, !aTicket.canUse(), !bTicket.canUse());
        }
        tickets.consume(a, aTicket);
        tickets.consume(b, bTicket);

        IdealMatchingDTO dto = new IdealMatchingDTO();
        dto.setMemberSeq1(a);
        dto.setMemberSeq2(b);
        dto.setScore(p.mutualScore());
        dto.setScore1To2(p.scoreAToB());
        dto.setScore2To1(p.scoreBToA());

        dao.insertMatching(dto);    // dto.idealMatchingSeq 채워짐
        dao.insertChatRoom(dto);    // dto.chatRoomSeq 채워짐

        int room = dto.getChatRoomSeq();
        dao.insertParticipant(room, a, "MEMBER");
        dao.insertParticipant(room, b, "MEMBER");
        dao.insertChatRoomList(room, a);
        dao.insertChatRoomList(room, b);

        // 두 사람 모두 MATCHED로 남겨 둔다
        // → 알림을 받은 화면이 상태 확인(status)으로 결과를 받아가며 행을 지운다
        //   (알림을 놓쳐도 다음 상태 확인 때 결과를 받음)
        forget(a);
        forget(b);
        return new Outcome(room, false, false);
    }

    private void endWaitingNoTicket(int memberSeq, String loginId) {
        if (dao.deleteWaitingQueue(memberSeq) > 0) {
            forget(memberSeq);
            notifyUser(loginId, Map.of("matchType", MATCH_TYPE, "status", NO_TICKET,
                    "message", "매칭권이 없어 매칭 대기가 종료됐어요."));
        }
    }

    private void notifyUser(String loginId, Map<String, Object> body) {
        try {
            messagingTemplate.convertAndSend("/sub/user/" + loginId + "/match", (Object) body);
        } catch (RuntimeException e) {
            // 알림 실패는 매칭 결과에 영향 없음 (화면이 상태 확인으로 결과를 받음)
            log.warn("이상형 매칭 알림 실패 ({}): {}", loginId, e.getMessage());
        }
    }

    // =========================================================
    // 매칭 상태 확인 (대기 중인 화면이 20초마다, 그리고 매칭 알림을 받았을 때 호출)
    // WAITING: 계속 대기 / MATCHED: 채팅방으로 이동 / IDLE: 대기열에 없음
    // 대기열 행 1개만 PK로 조회한다 (후보 탐색은 스케줄러가 함)
    // =========================================================
    public IdealMatchResultDTO status(String loginId) {
        int me = getMemberSeq(loginId);

        String queue = dao.selectQueueStatus(me);
        if (QUEUE_MATCHED.equals(queue)) {
            return receiveMatched(me);
        }
        if (QUEUE_WAITING.equals(queue)) {
            lastSeenAt.put(me, clock.getAsLong());   // 아직 화면을 보고 있음
            return IdealMatchResultDTO.waiting();
        }
        forget(me);
        return IdealMatchResultDTO.idle();
    }

    // =========================================================
    // 대기 취소
    // =========================================================
    public void cancel(String loginId) {
        int me = getMemberSeq(loginId);

        forget(me);
        if (dao.deleteWaitingQueue(me) == 0) {
            // 지워진 게 없음 → 이미 매칭됐거나 대기 중이 아님
            if (QUEUE_MATCHED.equals(dao.selectQueueStatus(me))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 매칭이 완료됐어요.");
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "대기 중인 매칭이 없어요.");
        }
    }

    // =========================================================
    // 잔여 매칭권 (메인 화면 표시용)
    // =========================================================
    public IdealTicketDTO ticket(String loginId) {
        return tickets.summary(getMemberSeq(loginId));
    }

    // =========================================================
    // 채팅창 사이드: 상대 프로필
    // =========================================================
    public IdealPartnerProfileDTO partnerProfile(String loginId, int chatRoomSeq) {
        int me = getMemberSeq(loginId);

        IdealPartnerProfileDTO partner = dao.selectPartnerProfile(chatRoomSeq, me);
        if (partner == null) {
            // 매칭(이상형/블라인드 GO) 방이 아니거나 내가 참여한 방이 아님
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "매칭으로 연결된 채팅방이 아니에요.");
        }
        return partner;
    }

    // =========================================================
    // 내부 공통
    // =========================================================

    // 다른 사람이 나를 매칭한 결과를 받아가고 대기열에서 빠짐
    private IdealMatchResultDTO receiveMatched(int me) {
        forget(me);
        IdealMatchingDTO m = dao.selectLatestMatching(me);
        dao.deleteMyQueue(me);

        if (m == null) {
            // 매칭 이력이 없는 비정상 상태 → 대기열만 정리하고 다시 시작하게 함
            return IdealMatchResultDTO.idle();
        }

        int partner = (m.getMemberSeq1() == me) ? m.getMemberSeq2() : m.getMemberSeq1();
        return new IdealMatchResultDTO("MATCHED", partner,
                m.getIdealMatchingSeq(), m.getChatRoomSeq(), m.getScore());
    }

    // =========================================================
    // 나간 대기자 정리 (IdealMatchingScheduler가 10초마다 호출)
    // 창을 강제로 닫거나 네트워크가 끊기면 취소 요청이 오지 않아 대기열에 계속 남는다
    // → STALE_MILLIS 동안 상태 확인이 없는 WAITING 행을 지운다
    // =========================================================
    public void removeStaleWaiting() {
        long now = clock.getAsLong();
        for (int seq : dao.selectWaitingMembers()) {
            // 기록이 없으면(서버 재시작 등) 지금부터 잰다
            Long seen = lastSeenAt.putIfAbsent(seq, now);
            if (seen != null && now - seen > STALE_MILLIS) {
                dao.deleteWaitingQueue(seq);   // 그 사이 매칭됐으면 0건 (WAITING만 지움)
                forget(seq);
            }
        }
    }

    // 대기 관련 메모리 기록 정리
    private void forget(int memberSeq) {
        lastSeenAt.remove(memberSeq);
    }

    // 로그인 아이디 → 회원 번호
    private int getMemberSeq(String loginId) {
        Integer seq = dao.selectMemberSeqByLoginId(loginId);
        if (seq == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "회원 정보를 찾을 수 없어요.");
        }
        return seq;
    }
}