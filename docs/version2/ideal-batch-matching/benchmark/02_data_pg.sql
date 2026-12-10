-- 가상 데이터 (실제 회원 정보 아님): 회원 10만 명, 차단 5만, 친구 10만, 매칭 이력 5만
-- 선택지는 프론트 onboardingOptions.js와 같은 값을 사용
SELECT setseed(0.42);

INSERT INTO member
SELECT i, 'user' || i, CASE WHEN i % 2 = 0 THEN 'M' ELSE 'F' END,
       (current_date - ((20 + floor(random() * 26))::int * 365 + floor(random() * 365)::int)),
       'ACTIVE'
FROM generate_series(1, 100000) i;

INSERT INTO member_profile
SELECT i, i,
       (ARRAY['ISTJ','ISFJ','INFJ','INTJ','ISTP','ISFP','INFP','INTP','ESTP','ESFP','ENFP','ENTP','ESTJ','ESFJ','ENFJ','ENTJ'])[1 + floor(random() * 16)::int],
       CASE WHEN i % 2 = 0 THEN 165 + floor(random() * 25)::int ELSE 152 + floor(random() * 22)::int END,
       (ARRAY['안 마셔요','가끔','자주'])[1 + floor(random() * 3)::int],
       (ARRAY['비흡연','비흡연','비흡연','흡연','금연 중'])[1 + floor(random() * 5)::int],
       CASE WHEN i % 2 = 0 THEN (ARRAY['군필','군필','군필','미필','복무 중','면제'])[1 + floor(random() * 6)::int] END,
       CASE WHEN random() < 0.8 THEN (ARRAY['마른','보통','근육질','통통한'])[1 + floor(random() * 4)::int] END
FROM generate_series(1, 100000) i;

-- 이상형: 80%가 입력, 항목마다 일부만 입력
INSERT INTO ideal_type
SELECT i, 'user' || i,
       a - (2 + floor(random() * 6)::int), a + (2 + floor(random() * 6)::int),
       CASE WHEN random() < 0.6 THEN (CASE WHEN i % 2 = 0 THEN 150 ELSE 170 END) + floor(random() * 10)::int END,
       CASE WHEN random() < 0.3 THEN (CASE WHEN i % 2 = 0 THEN 170 ELSE 185 END) + floor(random() * 10)::int END,
       CASE WHEN random() < 0.5 THEN (ARRAY['보통','마른, 보통','보통, 근육질','근육질','마른','통통한, 보통'])[1 + floor(random() * 6)::int] END,
       CASE WHEN r < 0.1 THEN 'ISTJ, ISFJ, INFJ, INTJ, ISTP, ISFP, INFP, INTP, ESTP, ESFP, ENFP, ENTP, ESTJ, ESFJ, ENFJ, ENTJ'
            WHEN r < 0.5 THEN (ARRAY['ENFP','INTJ, ENFP','ISTJ, ESTJ, INFJ','ENFJ, INFP','ESFP, ISFJ, ENTP, INTP'])[1 + floor(random() * 5)::int] END,
       CASE WHEN random() < 0.7 THEN (ARRAY['비흡연자만','비흡연자만','상관없음'])[1 + floor(random() * 3)::int] END,
       CASE WHEN random() < 0.6 THEN (ARRAY['상관없음','안 마시는 분','가끔 마시는 분','잘 마시는 분'])[1 + floor(random() * 4)::int] END,
       CASE WHEN i % 2 = 1 AND random() < 0.5 THEN (ARRAY['상관없음','군필','군필, 면제','군필, 복무 중'])[1 + floor(random() * 4)::int] END
FROM (
    SELECT m.member_seq i, extract(year FROM age(m.birth_date))::int a, random() r
    FROM member m
) x
WHERE random() < 0.8;

INSERT INTO member_block
SELECT row_number() OVER (), a, b FROM (
    SELECT DISTINCT 1 + floor(random() * 100000)::int a, 1 + floor(random() * 100000)::int b
    FROM generate_series(1, 52000)
) t WHERE a <> b LIMIT 50000;

INSERT INTO member_friend
SELECT row_number() OVER (), a, b, CASE WHEN random() < 0.7 THEN 'ACCEPTED' ELSE 'PENDING' END FROM (
    SELECT DISTINCT 1 + floor(random() * 100000)::int a, 1 + floor(random() * 100000)::int b
    FROM generate_series(1, 104000)
) t WHERE a <> b LIMIT 100000;

INSERT INTO ideal_matching
SELECT i, 2 * (1 + floor(random() * 50000)::int), 2 * (1 + floor(random() * 50000)::int) - 1,
       now() - random() * interval '30 days'
FROM generate_series(1, 50000) i;

INSERT INTO sys_matching_config VALUES
 ('IDEAL_MIN_SCORE','70'),('IDEAL_MIN_SCORE_FLOOR','40'),('IDEAL_RELAX_STEP','10'),('IDEAL_RELAX_SEC','30'),
 ('W_SMOKING','3'),('W_DRINKING','2'),('W_HEIGHT','2'),('W_MBTI','1'),('W_MILITARY','2'),('W_BODY','2');

VACUUM ANALYZE;
