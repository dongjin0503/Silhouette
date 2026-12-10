/* [개선 후] selectBatchExcludedPairs 를 PostgreSQL로 옮긴 것 (5초마다 1번) */
WITH w AS (
    SELECT member_seq FROM match_queue WHERE match_type = 'IDEAL' AND status = 'WAITING'
)
SELECT LEAST(b.member_seq, b.blocked_member_seq)::bigint * 4294967296 + GREATEST(b.member_seq, b.blocked_member_seq) AS pair_key
FROM member_block b
WHERE b.member_seq IN (SELECT member_seq FROM w) AND b.blocked_member_seq IN (SELECT member_seq FROM w)
UNION
SELECT LEAST(f.member_seq, f.friend_member_seq)::bigint * 4294967296 + GREATEST(f.member_seq, f.friend_member_seq)
FROM member_friend f
WHERE f.friend_status = 'ACCEPTED'
  AND f.member_seq IN (SELECT member_seq FROM w) AND f.friend_member_seq IN (SELECT member_seq FROM w)
UNION
SELECT LEAST(im.member_seq_1, im.member_seq_2)::bigint * 4294967296 + GREATEST(im.member_seq_1, im.member_seq_2)
FROM ideal_matching im
WHERE im.matched_at > now() - interval '7 days'
  AND im.member_seq_1 IN (SELECT member_seq FROM w) AND im.member_seq_2 IN (SELECT member_seq FROM w)
