package com.app.silhouette.matching;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import com.app.silhouette.matching.IdealScoreCalculator.Member;

// 예전 SQL(selectCandidate)의 점수 규칙을 메모리 계산이 그대로 따르는지
class IdealScoreCalculatorTest {

    IdealScoreConfig cfg = new IdealScoreConfig();   // 기본 가중치: 키2 MBTI1 흡연3 음주2 병역2 체형2

    IdealWaiterDTO w(String gender, int age) {
        IdealWaiterDTO w = new IdealWaiterDTO();
        w.setMemberSeq(1); w.setGender(gender); w.setAge(age);
        return w;
    }

    double score(IdealWaiterDTO from, IdealWaiterDTO to) {
        return IdealScoreCalculator.score(new Member(from, cfg), new Member(to, cfg));
    }

    @Test void thresholdDropsEvery30SecondsUntilFloor() {
        assertEquals(70, IdealScoreCalculator.threshold(0, cfg));
        assertEquals(70, IdealScoreCalculator.threshold(29, cfg));
        assertEquals(60, IdealScoreCalculator.threshold(30, cfg));
        assertEquals(50, IdealScoreCalculator.threshold(60, cfg));
        assertEquals(40, IdealScoreCalculator.threshold(90, cfg));
        assertEquals(40, IdealScoreCalculator.threshold(3600, cfg));
    }

    @Test void noIdealTypeMeansFullScore() {
        assertEquals(100.0, score(w("M", 30), w("F", 30)));
    }

    @Test void onlyEnteredItemsAreWeighted() {
        IdealWaiterDTO me = w("M", 30);
        me.setMinHeight(160);                  // 키(2)만 반영
        me.setSmokingPref("비흡연자만");          // 흡연(3)
        IdealWaiterDTO you = w("F", 30);
        you.setHeight(165);                    // 키 맞음
        you.setSmoking("흡연");                 // 흡연 안 맞음
        assertEquals(2.0 / 5 * 100, score(me, you), 1e-9);
    }

    @Test void anyChoiceIsFullScore() {
        IdealWaiterDTO me = w("F", 30);
        me.setSmokingPref("상관없음");
        me.setDrinkingPref("상관없음");
        me.setMilitaryPref("군필, 상관없음");
        me.setMbtiPref("ISTJ, ISFJ, INFJ, INTJ, ISTP, ISFP, INFP, INTP, ESTP, ESFP, ENFP, ENTP, ESTJ, ESFJ, ENFJ, ENTJ");
        IdealWaiterDTO you = w("M", 30);
        you.setSmoking("흡연"); you.setDrinking("자주"); you.setMilitaryStatus("미필"); you.setMbti("ENFP");
        assertEquals(100.0, score(me, you));
    }

    @Test void listItemsMatchIgnoringSpaces() {
        IdealWaiterDTO me = w("F", 30);
        me.setMbtiPref("ENFP, INTJ");
        me.setBodyTypePref("보통, 슬림 탄탄");
        IdealWaiterDTO you = w("M", 30);
        you.setMbti("INTJ");
        you.setBodyType("슬림탄탄");
        assertEquals(100.0, score(me, you));
        you.setMbti("ISTJ");
        assertEquals(2.0 / 3 * 100, score(me, you), 1e-9);   // MBTI(1) 틀림, 체형(2) 맞음
    }

    @Test void bodyTypeIgnoredWhenPartnerDidNotEnterIt() {
        IdealWaiterDTO me = w("F", 30);
        me.setBodyTypePref("보통");
        IdealWaiterDTO you = w("M", 30);
        assertEquals(100.0, score(me, you));                 // 반영할 항목 없음 → 100
    }

    @Test void drinkingChoicesMap() {
        IdealWaiterDTO me = w("F", 30);
        me.setDrinkingPref("가끔 마시는 분");
        IdealWaiterDTO you = w("M", 30);
        you.setDrinking("가끔");
        assertEquals(100.0, score(me, you));
        you.setDrinking("자주");
        assertEquals(0.0, score(me, you));
    }

    @Test void canPairNeedsOppositeGenderAndBothAgeRanges() {
        IdealWaiterDTO a = w("M", 30); a.setAgeMin(25); a.setAgeMax(32);
        IdealWaiterDTO b = w("F", 28); b.setAgeMin(29); b.setAgeMax(35);
        assertTrue(IdealScoreCalculator.canPair(new Member(a, cfg), new Member(b, cfg)));

        b.setAgeMin(31);                                       // 내 나이(30)가 상대 범위 밖
        assertFalse(IdealScoreCalculator.canPair(new Member(a, cfg), new Member(b, cfg)));

        IdealWaiterDTO c = w("M", 28);                         // 같은 성별
        assertFalse(IdealScoreCalculator.canPair(new Member(a, cfg), new Member(c, cfg)));
    }
}
