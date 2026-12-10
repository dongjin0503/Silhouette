package com.app.silhouette.matching;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

class IdealPairMatcherTest {

    IdealScoreConfig cfg = new IdealScoreConfig();

    IdealWaiterDTO w(int seq, String gender, long waitedSec) {
        IdealWaiterDTO w = new IdealWaiterDTO();
        w.setMemberSeq(seq); w.setLoginId("u" + seq); w.setGender(gender); w.setAge(30); w.setWaitedSec(waitedSec);
        w.setHeight(170); w.setSmoking("비흡연");
        return w;
    }

    List<IdealPairMatcher.Pair> match(List<IdealWaiterDTO> ws, Set<Long> excl) {
        return IdealPairMatcher.match(ws, excl, cfg, new Random(1)).pairs();
    }

    @Test void highestMutualScorePairsFirst() {
        // 여성 10은 흡연자를 싫어함 → 남성 1(흡연)보다 남성 2(비흡연)와 점수가 높음
        IdealWaiterDTO m1 = w(1, "M", 0); m1.setSmoking("흡연");
        IdealWaiterDTO m2 = w(2, "M", 0);
        IdealWaiterDTO f10 = w(10, "F", 0); f10.setSmokingPref("비흡연자만"); f10.setMinHeight(160);

        List<IdealPairMatcher.Pair> pairs = match(List.of(m1, m2, f10), Set.of());
        assertEquals(1, pairs.size());
        assertEquals(2, pairs.get(0).a().getMemberSeq());
        assertEquals(10, pairs.get(0).b().getMemberSeq());
        assertEquals(100.0, pairs.get(0).mutualScore());
    }

    @Test void oneMemberIsPickedOnlyOnce() {
        List<IdealPairMatcher.Pair> pairs = match(List.of(w(1, "M", 0), w(2, "M", 0), w(3, "M", 0), w(10, "F", 0), w(11, "F", 0)), Set.of());
        assertEquals(2, pairs.size());
        long distinct = pairs.stream().flatMap(p -> java.util.stream.Stream.of(p.a(), p.b())).distinct().count();
        assertEquals(4, distinct);
    }

    @Test void lowerThresholdOfTheTwoIsUsed() {
        // 상호 점수 = √(100 × 25) = 50
        IdealWaiterDTO m = w(1, "M", 0);
        m.setSmokingPref("비흡연자만"); m.setMinHeight(160);
        IdealWaiterDTO f = w(10, "F", 0);
        f.setHeight(150); f.setSmokingPref("비흡연자만");          // m → f: 키(2) 틀림, 흡연(3) 맞음 = 60
        f.setDrinkingPref("잘 마시는 분");                          // f → m: 흡연(3) 맞음, 음주(2) 틀림 = 60
        // 둘 다 막 들어옴(기준 70) → 성사 안 됨
        assertTrue(match(List.of(m, f), Set.of()).isEmpty());
        // f가 90초 기다림(기준 40) → 상대가 방금 왔어도(기준 70) 낮은 쪽 기준으로 성사
        f.setWaitedSec(90L);
        List<IdealPairMatcher.Pair> pairs = match(List.of(m, f), Set.of());
        assertEquals(1, pairs.size());
        assertEquals(60.0, pairs.get(0).mutualScore());
    }

    @Test void excludedRelationIsSkipped() {
        assertTrue(match(List.of(w(1, "M", 0), w(10, "F", 0)), Set.of(IdealPairMatcher.key(10, 1))).isEmpty());
    }

    @Test void sameGenderIsNeverPaired() {
        assertTrue(match(List.of(w(1, "M", 0), w(2, "M", 0)), Set.of()).isEmpty());
    }

    @Test void tieIsBrokenRandomly() {
        // 모두 100점 → 어떤 여성이 남성 1과 짝지어지는지 시드에 따라 달라짐
        List<IdealWaiterDTO> ws = List.of(w(1, "M", 0), w(10, "F", 0), w(11, "F", 0));
        java.util.Set<Integer> partners = new java.util.HashSet<>();
        for (int seed = 0; seed < 20; seed++) {
            partners.add(IdealPairMatcher.match(ws, Set.of(), cfg, new Random(seed)).pairs().get(0).b().getMemberSeq());
        }
        assertEquals(Set.of(10, 11), partners);
    }
}
