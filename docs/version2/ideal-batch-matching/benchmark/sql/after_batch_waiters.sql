/* [개선 후] selectBatchWaiters 를 PostgreSQL로 옮긴 것 (5초마다 1번) */
SELECT q.member_seq, m.login_id, m.gender,
       extract(year FROM age(m.birth_date))::int AS age,
       floor(extract(epoch FROM (now() - q.requested_at)))::bigint AS waited_sec,
       p.height, p.mbti, p.smoking, p.drinking, p.military_status, p.body_type,
       it.age_min, it.age_max, it.min_height, it.max_height, it.mbti_pref,
       it.smoking_pref, it.drinking_pref, it.military_pref, it.body_type AS body_type_pref
FROM match_queue q
JOIN member m           ON m.member_seq = q.member_seq
JOIN member_profile p   ON p.member_seq = q.member_seq
LEFT JOIN ideal_type it ON it.login_id  = m.login_id
WHERE q.match_type = 'IDEAL'
AND q.status = 'WAITING'
AND m.member_status = 'ACTIVE'
ORDER BY q.requested_at, q.member_seq
