/* [개선 전] selectCandidate (ideal-matching-mapper.xml) 를 PostgreSQL로 옮긴 것
   대기자 1명이 3초마다 실행. ${me} = 내 회원 번호, ${waited} = 내가 대기한 초
   Oracle → PostgreSQL: NVL→COALESCE, MONTHS_BETWEEN→age(), INSTR→strpos, REGEXP_COUNT→길이 차,
   ROWNUM=1→LIMIT 1, DBMS_RANDOM→random(), Oracle의 NULL||'x'='x' 동작은 COALESCE(x,'')로 맞춤 */
WITH cfg AS (
    SELECT
        COALESCE(MAX(CASE config_key WHEN 'IDEAL_MIN_SCORE' THEN config_value::numeric END), 70) AS min_score,
        COALESCE(MAX(CASE config_key WHEN 'W_SMOKING'  THEN config_value::numeric END), 3) AS w_smoking,
        COALESCE(MAX(CASE config_key WHEN 'W_DRINKING' THEN config_value::numeric END), 2) AS w_drinking,
        COALESCE(MAX(CASE config_key WHEN 'W_HEIGHT'   THEN config_value::numeric END), 2) AS w_height,
        COALESCE(MAX(CASE config_key WHEN 'W_MBTI'     THEN config_value::numeric END), 1) AS w_mbti,
        COALESCE(MAX(CASE config_key WHEN 'W_MILITARY' THEN config_value::numeric END), 2) AS w_military,
        COALESCE(MAX(CASE config_key WHEN 'W_BODY'     THEN config_value::numeric END), 2) AS w_body,
        COALESCE(MAX(CASE config_key WHEN 'IDEAL_MIN_SCORE_FLOOR' THEN config_value::numeric END), 40) AS floor_score,
        COALESCE(MAX(CASE config_key WHEN 'IDEAL_RELAX_STEP'      THEN config_value::numeric END), 10) AS relax_step,
        COALESCE(MAX(CASE config_key WHEN 'IDEAL_RELAX_SEC'       THEN config_value::numeric END), 30) AS relax_sec
    FROM sys_matching_config
),
th AS (
    SELECT LEAST(min_score, GREATEST(floor_score,
           min_score - relax_step * floor(${waited} / NULLIF(relax_sec, 0)))) AS min_score
    FROM cfg
),
me AS (
    SELECT m.member_seq, m.gender, extract(year FROM age(m.birth_date)) AS age, it.age_min, it.age_max
    FROM member m
    LEFT JOIN ideal_type it ON it.login_id = m.login_id
    WHERE m.member_seq = ${me}
),
cand AS (
    SELECT q.member_seq
    FROM match_queue q
    JOIN member m         ON m.member_seq = q.member_seq
    JOIN member_profile p ON p.member_seq = q.member_seq
    LEFT JOIN ideal_type it ON it.login_id = m.login_id
    CROSS JOIN me
    WHERE q.match_type = 'IDEAL'
      AND q.status     = 'WAITING'
      AND q.member_seq <> me.member_seq
      AND m.member_status = 'ACTIVE'
      AND m.gender <> me.gender
      AND extract(year FROM age(m.birth_date)) BETWEEN COALESCE(me.age_min, 0) AND COALESCE(me.age_max, 200)
      AND me.age BETWEEN COALESCE(it.age_min, 0) AND COALESCE(it.age_max, 200)
      AND NOT EXISTS (
          SELECT 1 FROM member_block b
          WHERE (b.member_seq = me.member_seq AND b.blocked_member_seq = q.member_seq)
             OR (b.member_seq = q.member_seq  AND b.blocked_member_seq = me.member_seq))
      AND NOT EXISTS (
          SELECT 1 FROM member_friend f
          WHERE f.friend_status = 'ACCEPTED'
            AND ((f.member_seq = me.member_seq AND f.friend_member_seq = q.member_seq)
              OR (f.member_seq = q.member_seq  AND f.friend_member_seq = me.member_seq)))
      AND NOT EXISTS (
          SELECT 1 FROM ideal_matching im
          WHERE ((im.member_seq_1 = me.member_seq AND im.member_seq_2 = q.member_seq)
              OR (im.member_seq_1 = q.member_seq  AND im.member_seq_2 = me.member_seq))
            AND im.matched_at > now() - interval '7 days')
),
dir AS (
    SELECT ${me} AS from_seq, member_seq AS to_seq FROM cand
    UNION ALL
    SELECT member_seq, ${me} FROM cand
),
item AS (
    SELECT d.from_seq, d.to_seq,
        CASE WHEN it.min_height IS NOT NULL OR it.max_height IS NOT NULL THEN c.w_height ELSE 0 END AS a_height,
        CASE WHEN tp.height BETWEEN COALESCE(it.min_height, 0) AND COALESCE(it.max_height, 300) THEN 1 ELSE 0 END AS h_height,
        CASE WHEN it.mbti_pref IS NOT NULL THEN c.w_mbti ELSE 0 END AS a_mbti,
        CASE WHEN length(it.mbti_pref) - length(replace(it.mbti_pref, ',', '')) >= 15 THEN 1
             WHEN strpos(',' || replace(it.mbti_pref, ' ', '') || ',', ',' || COALESCE(tp.mbti, '') || ',') > 0 THEN 1 ELSE 0 END AS h_mbti,
        CASE WHEN it.smoking_pref IN ('비흡연자만', '상관없음') THEN c.w_smoking ELSE 0 END AS a_smoking,
        CASE WHEN it.smoking_pref = '상관없음' THEN 1 WHEN tp.smoking = '비흡연' THEN 1 ELSE 0 END AS h_smoking,
        CASE WHEN it.drinking_pref IS NOT NULL THEN c.w_drinking ELSE 0 END AS a_drinking,
        CASE
            WHEN it.drinking_pref = '상관없음' THEN 1
            WHEN it.drinking_pref = '안 마시는 분'   AND tp.drinking = '안 마셔요' THEN 1
            WHEN it.drinking_pref = '가끔 마시는 분' AND tp.drinking = '가끔'     THEN 1
            WHEN it.drinking_pref = '잘 마시는 분'   AND tp.drinking = '자주'     THEN 1
            ELSE 0
        END AS h_drinking,
        CASE WHEN it.military_pref IS NOT NULL THEN c.w_military ELSE 0 END AS a_military,
        CASE WHEN strpos(',' || replace(it.military_pref, ' ', '') || ',', ',상관없음,') > 0 THEN 1
             WHEN strpos(',' || replace(it.military_pref, ' ', '') || ',', ',' || COALESCE(replace(tp.military_status, ' ', ''), '') || ',') > 0
             THEN 1 ELSE 0 END AS h_military,
        CASE WHEN it.body_type IS NOT NULL AND tp.body_type IS NOT NULL THEN c.w_body ELSE 0 END AS a_body,
        CASE WHEN strpos(',' || replace(it.body_type, ' ', '') || ',', ',' || COALESCE(replace(tp.body_type, ' ', ''), '') || ',') > 0
             THEN 1 ELSE 0 END AS h_body
    FROM dir d
    JOIN member fm          ON fm.member_seq = d.from_seq
    LEFT JOIN ideal_type it ON it.login_id   = fm.login_id
    JOIN member_profile tp  ON tp.member_seq = d.to_seq
    CROSS JOIN cfg c
),
dir_score AS (
    SELECT from_seq, to_seq,
           COALESCE((a_height*h_height + a_mbti*h_mbti + a_smoking*h_smoking + a_drinking*h_drinking
                   + a_military*h_military + a_body*h_body)
                  / NULLIF(a_height + a_mbti + a_smoking + a_drinking + a_military + a_body, 0) * 100, 100) AS score
    FROM item
)
SELECT ab.to_seq AS candidate_seq,
       round(ab.score, 2) AS score_me_to_cand,
       round(ba.score, 2) AS score_cand_to_me,
       round(sqrt(ab.score * ba.score), 2) AS mutual_score
FROM dir_score ab
JOIN dir_score ba ON ba.from_seq = ab.to_seq AND ba.to_seq = ab.from_seq
CROSS JOIN th
WHERE ab.from_seq = ${me}
  ${filter}
ORDER BY mutual_score DESC, random()
${limit}
