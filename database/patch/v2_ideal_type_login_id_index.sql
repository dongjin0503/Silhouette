-- =====================================================================
-- [version2] 이상형 매칭: IDEAL_TYPE(LOGIN_ID) 인덱스 추가
--
-- 이상형 매칭은 IDEAL_TYPE을 LOGIN_ID로 조인하는데 인덱스가 없어 매번 전체 스캔했다.
-- 회원당 이상형은 1개(ProfileService.saveIdeal: 있으면 UPDATE, 없으면 INSERT)라 UNIQUE로 만든다.
-- 이미 운영 중인 DB에 한 번만 실행 (새로 만드는 DB는 schema.sql에 포함됨)
-- =====================================================================

-- 1) 중복 확인: 결과가 0건이어야 UNIQUE 인덱스를 만들 수 있다
SELECT LOGIN_ID, COUNT(*) AS CNT
FROM IDEAL_TYPE
GROUP BY LOGIN_ID
HAVING COUNT(*) > 1;

-- 2) 중복이 있으면 가장 최근 것만 남기고 정리 (필요할 때만 주석을 풀고 실행)
-- DELETE FROM IDEAL_TYPE t
-- WHERE t.ROWID NOT IN (
--     SELECT MAX(ROWID) KEEP (DENSE_RANK LAST ORDER BY UPDATED_AT NULLS FIRST)
--     FROM IDEAL_TYPE GROUP BY LOGIN_ID
-- );
-- COMMIT;

-- 3) 인덱스 생성
CREATE UNIQUE INDEX UX_IDEAL_TYPE_LOGIN_ID ON IDEAL_TYPE (LOGIN_ID);
