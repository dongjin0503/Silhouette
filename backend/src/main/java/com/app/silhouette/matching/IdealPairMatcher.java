package com.app.silhouette.matching;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import com.app.silhouette.matching.IdealScoreCalculator.Member;

/*
 * 대기자 전체를 한 번에 짝짓기 (DB 없이 메모리에서)
 *
 *  1) 남녀 모든 쌍에 대해 필수 조건(이성·나이 범위·제외 관계)을 확인
 *  2) 양방향 점수와 상호 점수를 계산하고,
 *     상호 점수가 LEAST(두 사람의 기준점) 이상인 쌍만 남긴다
 *     → 오래 기다린 사람의 낮아진 기준점을 상대도 함께 쓴다
 *       (예전에는 오래 기다린 사람이 3초마다 직접 검색해서 같은 효과가 났음)
 *  3) 상호 점수가 높은 쌍부터, 이미 뽑힌 사람이 없는 쌍만 고른다 (같은 점수면 랜덤)
 *
 * 쌍 하나를 long 하나에 담아 정렬한다 (객체를 만들지 않아 1만 명 규모에서도 메모리·시간이 적게 듦)
 *   [점수×100 : 14비트][랜덤 : 15비트][i : 17비트][j : 17비트] = 63비트 (부호 비트는 항상 0)
 */
public final class IdealPairMatcher {

    // 한 번에 짝짓는 최대 인원 (인덱스 17비트)
    static final int MAX_WAITERS = (1 << 17) - 1;

    private IdealPairMatcher() {
    }

    // 성사된 한 쌍 (a, b와 점수)
    public record Pair(IdealWaiterDTO a, IdealWaiterDTO b,
                       double scoreAToB, double scoreBToA, double mutualScore) {
    }

    // 결과 + 측정용 숫자
    public record Result(List<Pair> pairs, long checkedPairs, long passedPairs) {
    }

    /**
     * @param waiters  대기자 (대기 시작 순서대로 들어오면 MAX_WAITERS를 넘을 때 오래 기다린 사람이 먼저 포함됨)
     * @param excluded 짝지으면 안 되는 관계 (차단·친구·최근 7일 매칭), key(memberSeq1, memberSeq2)
     */
    public static Result match(List<IdealWaiterDTO> waiters, Set<Long> excluded,
                               IdealScoreConfig cfg, Random random) {

        int n = Math.min(waiters.size(), MAX_WAITERS);
        Member[] m = new Member[n];
        int[] th = new int[n];
        for (int i = 0; i < n; i++) {
            m[i] = new Member(waiters.get(i), cfg);
            Long waited = waiters.get(i).getWaitedSec();
            th[i] = IdealScoreCalculator.threshold(waited == null ? 0 : waited, cfg);
        }
        int[][] excl = excludedByIndex(waiters, n, excluded);

        // 성별별로 나눠서 서로 다른 성별끼리만 비교
        Map<String, List<Integer>> byGender = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            if (m[i].gender != null) {
                byGender.computeIfAbsent(m[i].gender, k -> new ArrayList<>()).add(i);
            }
        }
        List<int[]> groups = new ArrayList<>();
        for (List<Integer> g : byGender.values()) {
            groups.add(g.stream().mapToInt(Integer::intValue).toArray());
        }

        LongList cand = new LongList();
        long checked = 0;
        for (int g1 = 0; g1 < groups.size(); g1++) {
            for (int g2 = g1 + 1; g2 < groups.size(); g2++) {
                for (int i : groups.get(g1)) {
                    for (int j : groups.get(g2)) {
                        checked++;
                        if (!IdealScoreCalculator.canPair(m[i], m[j]) || isExcluded(excl, i, m[j])) {
                            continue;
                        }
                        double ab = IdealScoreCalculator.score(m[i], m[j]);
                        double ba = IdealScoreCalculator.score(m[j], m[i]);
                        double mutual = IdealScoreCalculator.mutual(ab, ba);
                        if (mutual < Math.min(th[i], th[j])) {
                            continue;
                        }
                        long score100 = Math.round(IdealScoreCalculator.round2(mutual) * 100);   // 0 ~ 10000
                        long rnd = random.nextInt(1 << 15);
                        cand.add((score100 << 49) | (rnd << 34) | ((long) i << 17) | j);
                    }
                }
            }
        }

        // 점수 높은 쌍부터 → 두 사람 모두 아직 안 뽑혔으면 성사
        long[] sorted = cand.toSortedArray();
        boolean[] used = new boolean[n];
        List<Pair> pairs = new ArrayList<>();
        for (int k = sorted.length - 1; k >= 0; k--) {
            long v = sorted[k];
            int i = (int) ((v >>> 17) & MAX_WAITERS);
            int j = (int) (v & MAX_WAITERS);
            if (used[i] || used[j]) {
                continue;
            }
            used[i] = true;
            used[j] = true;
            double ab = IdealScoreCalculator.score(m[i], m[j]);
            double ba = IdealScoreCalculator.score(m[j], m[i]);
            pairs.add(new Pair(m[i].source(), m[j].source(),
                    IdealScoreCalculator.round2(ab), IdealScoreCalculator.round2(ba),
                    IdealScoreCalculator.round2(IdealScoreCalculator.mutual(ab, ba))));
        }
        return new Result(pairs, checked, sorted.length);
    }

    // 두 회원 번호로 만든 제외 관계 key (순서 무관)
    public static long key(int seq1, int seq2) {
        int lo = Math.min(seq1, seq2);
        int hi = Math.max(seq1, seq2);
        return ((long) lo << 32) | (hi & 0xffffffffL);
    }

    // 제외 관계를 대기자 인덱스별 "상대 회원 번호 정렬 배열"로 바꿔 둔다 (쌍마다 HashSet 조회를 피함)
    private static int[][] excludedByIndex(List<IdealWaiterDTO> waiters, int n, Set<Long> excluded) {
        int[][] result = new int[n][];
        if (excluded == null || excluded.isEmpty()) {
            return result;
        }
        Map<Integer, Integer> indexOf = new HashMap<>();
        for (int i = 0; i < n; i++) {
            indexOf.put(waiters.get(i).getMemberSeq(), i);
        }
        Map<Integer, List<Integer>> tmp = new HashMap<>();
        for (long k : excluded) {
            int lo = (int) (k >>> 32);
            int hi = (int) k;
            Integer li = indexOf.get(lo);
            Integer hiIdx = indexOf.get(hi);
            if (li != null && hiIdx != null) {
                tmp.computeIfAbsent(li, x -> new ArrayList<>()).add(hi);
                tmp.computeIfAbsent(hiIdx, x -> new ArrayList<>()).add(lo);
            }
        }
        tmp.forEach((idx, list) -> {
            int[] arr = list.stream().mapToInt(Integer::intValue).toArray();
            Arrays.sort(arr);
            result[idx] = arr;
        });
        return result;
    }

    private static boolean isExcluded(int[][] excl, int i, Member other) {
        int[] arr = excl[i];
        return arr != null && Arrays.binarySearch(arr, other.src.getMemberSeq()) >= 0;
    }

    // long을 박싱 없이 모으는 가변 배열
    private static final class LongList {
        private long[] a = new long[1024];
        private int size;

        void add(long v) {
            if (size == a.length) {
                a = Arrays.copyOf(a, a.length * 2);
            }
            a[size++] = v;
        }

        long[] toSortedArray() {
            long[] r = Arrays.copyOf(a, size);
            Arrays.sort(r);
            return r;
        }
    }
}
