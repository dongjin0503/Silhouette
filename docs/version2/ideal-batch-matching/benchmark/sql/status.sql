/* 상태 확인 (개선 전·후 공통): 대기열 행 1개 PK 조회 */
SELECT status FROM match_queue WHERE member_seq = ${me} AND match_type = 'IDEAL'
