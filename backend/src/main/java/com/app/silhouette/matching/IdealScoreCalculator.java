package com.app.silhouette.matching;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/*
 * 이상형 점수 계산 (DB 없이 메모리에서)
 *
 * 예전에는 후보 조회 쿼리(selectCandidate)가 SQL로 계산하던 내용을 그대로 옮긴 것
 *   - 필수 조건 : 이성 / 서로의 나이 범위
 *   - 점수 항목 : 키, MBTI, 흡연, 음주, 병역, 체형 (가중치는 SYS_MATCHING_CONFIG)
 *   - 한 방향 점수 = 맞은 항목 가중치 합 / 반영한 항목 가중치 합 × 100 (반영할 항목이 없으면 100)
 *   - 상호 점수 = √(A→B × B→A)
 *   - 이상형에서 "상관없음"을 직접 고른 항목은 만점
 *   - Oracle처럼 빈 문자열은 null로 본다
 *
 * 문자열 비교(쉼표 목록 분리, 공백 제거)는 회원마다 한 번만 해 두고(Member),
 * 쌍마다 하는 계산은 집합 조회와 덧셈만 하도록 만들었다.
 */
public final class IdealScoreCalculator {

    private static final String ANY = "상관없음";

    private IdealScoreCalculator() {
    }

    // ---------------------------------------------------------
    // 기준점: 대기가 길어질수록 낮춘다 (기본값: 0초 70 → 30초 60 → 60초 50 → 90초~ 40)
    // ---------------------------------------------------------
    public static int threshold(long waitedSec, IdealScoreConfig c) {
        if (c.getRelaxSec() <= 0) {
            return c.getMinScore();
        }
        long relaxed = c.getMinScore() - (long) c.getRelaxStep() * (Math.max(0, waitedSec) / c.getRelaxSec());
        return (int) Math.min(c.getMinScore(), Math.max(c.getFloorScore(), relaxed));
    }

    // ---------------------------------------------------------
    // 필수 조건: 이성 + 서로의 나이가 상대 이상형 나이 범위 안
    // ---------------------------------------------------------
    public static boolean canPair(Member a, Member b) {
        if (a.gender == null || b.gender == null || a.gender.equals(b.gender)) {
            return false;
        }
        if (a.age == null || b.age == null) {
            return false;
        }
        return a.ageMin <= b.age && b.age <= a.ageMax
            && b.ageMin <= a.age && a.age <= b.ageMax;
    }

    // ---------------------------------------------------------
    // 한 방향 점수: from의 이상형으로 to의 프로필을 평가 (0 ~ 100)
    // ---------------------------------------------------------
    public static double score(Member from, Member to) {
        int total = 0;      // 반영한 항목 가중치 합
        int hit = 0;        // 맞은 항목 가중치 합

        if (from.wHeight > 0) {
            total += from.wHeight;
            if (to.height != null && from.minHeight <= to.height && to.height <= from.maxHeight) {
                hit += from.wHeight;
            }
        }
        if (from.wMbti > 0) {
            total += from.wMbti;
            if (from.mbtiAny || from.mbtiPref.contains(to.mbti)) {
                hit += from.wMbti;
            }
        }
        if (from.wSmoking > 0) {
            total += from.wSmoking;
            if (from.smokingAny || "비흡연".equals(to.smoking)) {
                hit += from.wSmoking;
            }
        }
        if (from.wDrinking > 0) {
            total += from.wDrinking;
            if (drinkingHit(from.drinkingPref, to.drinking)) {
                hit += from.wDrinking;
            }
        }
        if (from.wMilitary > 0) {
            total += from.wMilitary;
            if (from.militaryAny || from.militaryPref.contains(to.military)) {
                hit += from.wMilitary;
            }
        }
        // 체형은 상대가 입력했을 때만 반영
        if (from.wBody > 0 && to.bodyTypeEntered) {
            total += from.wBody;
            if (from.bodyPref.contains(to.bodyType)) {
                hit += from.wBody;
            }
        }
        return total == 0 ? 100.0 : (double) hit / total * 100;
    }

    // 상호 점수 (반올림 전)
    public static double mutual(double aToB, double bToA) {
        return Math.sqrt(aToB * bToA);
    }

    // 소수 둘째 자리 반올림 (Oracle ROUND(x, 2)와 같음, 점수는 0 이상)
    public static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }

    // 음주: 이상형 선택지 ↔ 프로필 선택지
    private static boolean drinkingHit(String pref, String drinking) {
        if (ANY.equals(pref)) return true;
        if ("안 마시는 분".equals(pref))   return "안 마셔요".equals(drinking);
        if ("가끔 마시는 분".equals(pref)) return "가끔".equals(drinking);
        if ("잘 마시는 분".equals(pref))   return "자주".equals(drinking);
        return false;
    }

    // =========================================================
    // 회원 1명을 계산하기 좋은 모양으로 한 번만 정리해 둔 것
    // =========================================================
    public static final class Member {

        final IdealWaiterDTO src;

        // 필수 조건
        final String gender;
        final Integer age;
        final int ageMin;
        final int ageMax;

        // 상대가 나를 평가할 때 쓰는 내 프로필
        final Integer height;
        final String mbti;             // 쉼표 목록과 비교 (null이면 "")
        final String smoking;
        final String drinking;
        final String military;         // 공백 제거 (null이면 "")
        final String bodyType;         // 공백 제거 (null이면 "")
        final boolean bodyTypeEntered;

        // 내가 상대를 평가할 때 쓰는 이상형 (가중치 0이면 반영 안 함)
        final int wHeight, wMbti, wSmoking, wDrinking, wMilitary, wBody;
        final int minHeight, maxHeight;
        final boolean mbtiAny, smokingAny, militaryAny;
        final Set<String> mbtiPref, militaryPref, bodyPref;
        final String drinkingPref;

        public Member(IdealWaiterDTO w, IdealScoreConfig c) {
            this.src = w;
            this.gender = blankToNull(w.getGender());
            this.age = w.getAge();
            this.ageMin = w.getAgeMin() == null ? 0 : w.getAgeMin();
            this.ageMax = w.getAgeMax() == null ? 200 : w.getAgeMax();

            this.height = w.getHeight();
            this.mbti = nz(w.getMbti());
            this.smoking = blankToNull(w.getSmoking());
            this.drinking = blankToNull(w.getDrinking());
            this.military = nz(w.getMilitaryStatus()).replace(" ", "");
            this.bodyTypeEntered = blankToNull(w.getBodyType()) != null;
            this.bodyType = nz(w.getBodyType()).replace(" ", "");

            Integer minH = w.getMinHeight();
            Integer maxH = w.getMaxHeight();
            this.wHeight = (minH != null || maxH != null) ? c.getWHeight() : 0;
            this.minHeight = minH == null ? 0 : minH;
            this.maxHeight = maxH == null ? 300 : maxH;

            String mbtiPrefRaw = blankToNull(w.getMbtiPref());
            this.wMbti = mbtiPrefRaw != null ? c.getWMbti() : 0;
            // 마이페이지의 MBTI '상관없음'은 16개 전부로 저장됨(쉼표 15개)
            this.mbtiAny = mbtiPrefRaw != null && countComma(mbtiPrefRaw) >= 15;
            this.mbtiPref = tokens(mbtiPrefRaw);

            String smokingPrefRaw = blankToNull(w.getSmokingPref());
            this.wSmoking = ("비흡연자만".equals(smokingPrefRaw) || ANY.equals(smokingPrefRaw)) ? c.getWSmoking() : 0;
            this.smokingAny = ANY.equals(smokingPrefRaw);

            this.drinkingPref = blankToNull(w.getDrinkingPref());
            this.wDrinking = drinkingPref != null ? c.getWDrinking() : 0;

            String militaryPrefRaw = blankToNull(w.getMilitaryPref());
            this.wMilitary = militaryPrefRaw != null ? c.getWMilitary() : 0;
            this.militaryPref = tokens(militaryPrefRaw);
            this.militaryAny = militaryPref.contains(ANY);

            String bodyPrefRaw = blankToNull(w.getBodyTypePref());
            this.wBody = bodyPrefRaw != null ? c.getWBody() : 0;
            this.bodyPref = tokens(bodyPrefRaw);
        }

        public IdealWaiterDTO source() {
            return src;
        }

        // 'A, B' → {A, B} (공백 제거 후 쉼표로 분리, SQL의 INSTR(',목록,', ',값,')과 같은 결과)
        private static Set<String> tokens(String raw) {
            if (raw == null) {
                return Set.of();
            }
            return new HashSet<>(Arrays.asList(raw.replace(" ", "").split(",", -1)));
        }

        private static int countComma(String s) {
            int n = 0;
            for (int i = 0; i < s.length(); i++) {
                if (s.charAt(i) == ',') n++;
            }
            return n;
        }

        private static String nz(String s) {
            return s == null ? "" : s;
        }

        private static String blankToNull(String s) {
            return (s == null || s.isEmpty()) ? null : s;
        }
    }
}
