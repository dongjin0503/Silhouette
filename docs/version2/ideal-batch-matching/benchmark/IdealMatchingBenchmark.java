import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.app.silhouette.matching.IdealPairMatcher;
import com.app.silhouette.matching.IdealScoreCalculator;
import com.app.silhouette.matching.IdealScoreConfig;
import com.app.silhouette.matching.IdealWaiterDTO;

/*
 * 이상형 매칭 개선 전·후 측정 (PostgreSQL 16 + 실제 서비스 코드)
 *
 *  - 개선 전 : selectCandidate(SQL로 점수 계산)를 대기자 1명이 3초마다 실행
 *  - 개선 후 : 5초마다 selectBatchWaiters + selectBatchExcludedPairs 1번씩
 *              + 서버 메모리 계산(IdealPairMatcher, 백엔드 코드 그대로) + 20초마다 상태 확인(PK 조회)
 *
 * 측정 항목 (결과는 results/*.csv)
 *  1) query_time.csv  : 쿼리 1번 시간 (중앙값)
 *  2) load_model.csv  : 1)로 계산한 초당 필요 DB 시간(=코어 수)
 *  3) load_test.csv   : 실제로 그 빈도로 요청을 보내며 잰 DB CPU 사용량·응답 시간 (4코어 머신)
 *  4) equivalence.csv : SQL 점수와 Java 점수가 같은지 (후보 집합 + 점수)
 *  5) quality.csv     : 같은 대기자로 개선 전 방식과 개선 후 방식의 매칭 결과 비교
 *
 * 실행: run.sh 참고
 */
public class IdealMatchingBenchmark {

    static final String URL = System.getProperty("db.url", "jdbc:postgresql://localhost:5432/bench");
    static final String USER = System.getProperty("db.user", "bench");
    static final String PASS = System.getProperty("db.pass", "bench");
    static final int[] SIZES = {100, 500, 1000, 2000, 5000, 10000};

    static Path dir;
    static String sqlBefore, sqlWaiters, sqlExcluded, sqlStatus;
    static final IdealScoreConfig CFG = new IdealScoreConfig();   // 측정 DB의 SYS_MATCHING_CONFIG와 같은 기본값

    public static void main(String[] args) throws Exception {
        dir = Path.of(args.length > 0 ? args[0] : ".");
        Files.createDirectories(dir.resolve("results"));
        sqlBefore = read("sql/before_select_candidate.sql");
        sqlWaiters = read("sql/after_batch_waiters.sql");
        sqlExcluded = read("sql/after_batch_excluded.sql");
        sqlStatus = read("sql/status.sql");
        String only = System.getProperty("only", "all");

        try (Connection c = conn()) {
            exec(c, "DROP INDEX IF EXISTS ux_ideal_type_login_id");
            exec(c, "ANALYZE");

            if (only.equals("all") || only.equals("time")) {
                List<String> rows = new ArrayList<>();
                rows.add("waiters,before_ms,before_index_ms,batch_waiters_ms,batch_excluded_ms,batch_db_ms,java_calc_ms,candidate_pairs,matched_pairs,status_ms");
                Map<Integer, double[]> before = new LinkedHashMap<>();
                for (int n : SIZES) {
                    setQueue(c, n, 7);
                    before.put(n, new double[] {medianBefore(c, n, 15)});
                    log("before n=%d %.2fms", n, before.get(n)[0]);
                }
                exec(c, "CREATE UNIQUE INDEX ux_ideal_type_login_id ON ideal_type (login_id)");
                exec(c, "ANALYZE ideal_type");
                for (int n : SIZES) {
                    setQueue(c, n, 7);
                    double bi = medianBefore(c, n, 15);
                    double[] batch = medianBatch(c, 5);
                    double st = medianStatus(c, 200);
                    rows.add(String.format(Locale.ROOT, "%d,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%d,%d,%.4f",
                            n, before.get(n)[0], bi, batch[0], batch[1], batch[0] + batch[1], batch[2],
                            (long) batch[3], (long) batch[4], st));
                    log("after  n=%d beforeIdx=%.2fms db=%.2fms java=%.2fms status=%.3fms", n, bi, batch[0] + batch[1], batch[2], st);
                }
                write("results/query_time.csv", rows);
                writeModel(rows);
            }

            ensureIndex(c);
            if (only.equals("all") || only.equals("equiv")) {
                equivalence(c);
            }
            if (only.equals("all") || only.equals("quality")) {
                quality(c);
            }
            if (only.equals("all") || only.equals("load")) {
                loadTest(c);
            }
        }
    }

    // =========================================================
    // 대기열 만들기: 남녀 반반, 대기 시작은 0~120초 전 (기준점이 70~40으로 섞이게)
    // =========================================================
    static void setQueue(Connection c, int n, int seed) throws SQLException {
        exec(c, "TRUNCATE match_queue");
        exec(c, "SELECT setseed(" + (seed / 100.0) + ")");
        exec(c, "INSERT INTO match_queue (member_seq, match_type, status, requested_at) "
                + "SELECT member_seq, 'IDEAL', 'WAITING', now() - random() * interval '120 seconds' FROM ("
                + " (SELECT member_seq FROM member WHERE gender = 'M' ORDER BY random() LIMIT " + n / 2 + ")"
                + " UNION ALL (SELECT member_seq FROM member WHERE gender = 'F' ORDER BY random() LIMIT " + (n - n / 2) + ")) t");
        exec(c, "ANALYZE match_queue");
    }

    static void ensureIndex(Connection c) throws SQLException {
        exec(c, "CREATE UNIQUE INDEX IF NOT EXISTS ux_ideal_type_login_id ON ideal_type (login_id)");
        exec(c, "ANALYZE ideal_type");
    }

    // 대기자 중 k명이 각자 후보 조회 1번 → 중앙값(ms)
    static double medianBefore(Connection c, int n, int k) throws SQLException {
        List<long[]> ws = waiterSeqs(c);   // [seq, waitedSec]
        Collections.shuffle(ws, new Random(3));
        runBefore(c, ws.get(0)[0], ws.get(0)[1]);   // 워밍업
        double[] t = new double[k];
        for (int i = 0; i < k; i++) {
            long s = System.nanoTime();
            runBefore(c, ws.get(i % ws.size())[0], ws.get(i % ws.size())[1]);
            t[i] = (System.nanoTime() - s) / 1e6;
        }
        return median(t);
    }

    static int runBefore(Connection c, long me, long waited) throws SQLException {
        String sql = sqlBefore.replace("${me}", Long.toString(me)).replace("${waited}", Long.toString(waited))
                .replace("${filter}", "AND sqrt(ab.score * ba.score) >= th.min_score").replace("${limit}", "LIMIT 1");
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            int n = 0;
            while (rs.next()) n++;
            return n;
        }
    }

    // 일괄 매칭 k번 → [대기자 조회 ms, 제외 관계 조회 ms, Java 계산 ms, 후보 쌍 수, 성사 쌍 수] 중앙값
    static double[] medianBatch(Connection c, int k) throws SQLException {
        loadWaiters(c);
        loadExcluded(c);   // 워밍업
        List<IdealWaiterDTO> warm = loadWaiters(c);
        IdealPairMatcher.match(warm, loadExcluded(c), CFG, new Random(1));
        double[] a = new double[k], b = new double[k], j = new double[k];
        long cand = 0, pairs = 0;
        for (int i = 0; i < k; i++) {
            long s0 = System.nanoTime();
            List<IdealWaiterDTO> ws = loadWaiters(c);
            long s1 = System.nanoTime();
            Set<Long> ex = loadExcluded(c);
            long s2 = System.nanoTime();
            IdealPairMatcher.Result r = IdealPairMatcher.match(ws, ex, CFG, new Random(i));
            long s3 = System.nanoTime();
            a[i] = (s1 - s0) / 1e6;
            b[i] = (s2 - s1) / 1e6;
            j[i] = (s3 - s2) / 1e6;
            cand = r.passedPairs();
            pairs = r.pairs().size();
        }
        return new double[] {median(a), median(b), median(j), cand, pairs};
    }

    static double medianStatus(Connection c, int k) throws SQLException {
        List<long[]> ws = waiterSeqs(c);
        double[] t = new double[k];
        for (int i = 0; i < k; i++) {
            long s = System.nanoTime();
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery(sqlStatus.replace("${me}", Long.toString(ws.get(i % ws.size())[0])))) {
                rs.next();
            }
            t[i] = (System.nanoTime() - s) / 1e6;
        }
        return median(t);
    }

    static List<IdealWaiterDTO> loadWaiters(Connection c) throws SQLException {
        List<IdealWaiterDTO> list = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sqlWaiters)) {
            while (rs.next()) {
                IdealWaiterDTO w = new IdealWaiterDTO();
                w.setMemberSeq(rs.getInt("member_seq"));
                w.setLoginId(rs.getString("login_id"));
                w.setGender(rs.getString("gender"));
                w.setAge(intOrNull(rs, "age"));
                w.setWaitedSec(rs.getLong("waited_sec"));
                w.setHeight(intOrNull(rs, "height"));
                w.setMbti(rs.getString("mbti"));
                w.setSmoking(rs.getString("smoking"));
                w.setDrinking(rs.getString("drinking"));
                w.setMilitaryStatus(rs.getString("military_status"));
                w.setBodyType(rs.getString("body_type"));
                w.setAgeMin(intOrNull(rs, "age_min"));
                w.setAgeMax(intOrNull(rs, "age_max"));
                w.setMinHeight(intOrNull(rs, "min_height"));
                w.setMaxHeight(intOrNull(rs, "max_height"));
                w.setMbtiPref(rs.getString("mbti_pref"));
                w.setSmokingPref(rs.getString("smoking_pref"));
                w.setDrinkingPref(rs.getString("drinking_pref"));
                w.setMilitaryPref(rs.getString("military_pref"));
                w.setBodyTypePref(rs.getString("body_type_pref"));
                list.add(w);
            }
        }
        return list;
    }

    static Set<Long> loadExcluded(Connection c) throws SQLException {
        Set<Long> set = new HashSet<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sqlExcluded)) {
            while (rs.next()) set.add(rs.getLong(1));
        }
        return set;
    }

    static List<long[]> waiterSeqs(Connection c) throws SQLException {
        List<long[]> list = new ArrayList<>();
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT member_seq, floor(extract(epoch FROM now() - requested_at))::bigint FROM match_queue ORDER BY member_seq")) {
            while (rs.next()) list.add(new long[] {rs.getLong(1), rs.getLong(2)});
        }
        return list;
    }

    // =========================================================
    // 2) 부하 계산: 초당 필요한 DB 시간(ms/s ÷ 1000 = 코어 수)
    //    개선 전: 대기자 N명 × (1/3초) × (후보 조회 + 상태 조회)
    //    개선 후: (일괄 조회 2번) / 5초 + 대기자 N명 × (1/20초) × 상태 조회
    // =========================================================
    static void writeModel(List<String> timeRows) throws Exception {
        List<String> out = new ArrayList<>();
        out.add("waiters,before_req_per_sec,before_cores,before_index_cores,after_req_per_sec,after_db_cores,after_server_cores,"
                + "before_util_4core_pct,before_index_util_4core_pct,after_util_4core_pct");
        for (String r : timeRows.subList(1, timeRows.size())) {
            String[] v = r.split(",");
            int n = Integer.parseInt(v[0]);
            double before = Double.parseDouble(v[1]), beforeIdx = Double.parseDouble(v[2]);
            double batchDb = Double.parseDouble(v[5]), java = Double.parseDouble(v[6]), status = Double.parseDouble(v[9]);
            double reqBefore = n / 3.0, reqAfter = n / 20.0;
            double coresBefore = reqBefore * (before + status) / 1000;
            double coresBeforeIdx = reqBefore * (beforeIdx + status) / 1000;
            double coresAfter = (batchDb / 5.0 + reqAfter * status) / 1000;
            double server = java / 5.0 / 1000;
            out.add(String.format(Locale.ROOT, "%d,%.1f,%.4f,%.4f,%.1f,%.5f,%.5f,%.2f,%.2f,%.4f",
                    n, reqBefore, coresBefore, coresBeforeIdx, reqAfter, coresAfter, server,
                    coresBefore / 4 * 100, coresBeforeIdx / 4 * 100, coresAfter / 4 * 100));
        }
        write("results/load_model.csv", out);
    }

    // =========================================================
    // 3) 실제 부하 시험: 정해진 빈도로 요청을 계속 보내며 DB 프로세스 CPU 사용량과 응답 시간을 잰다
    //    응답 시간은 "보내기로 한 시각"부터 잼 → DB가 밀리면 기다린 시간까지 포함됨
    // =========================================================
    static void loadTest(Connection c0) throws Exception {
        int seconds = Integer.getInteger("load.seconds", 20);
        int[] ns = {100, 300, 500, 1000, 2000};
        List<String> out = new ArrayList<>();
        out.add("mode,waiters,target_req_per_sec,sent,completed,achieved_req_per_sec,db_cpu_cores,db_util_4core_pct,p50_ms,p95_ms,p99_ms,max_backlog");
        for (int n : ns) {
            setQueue(c0, n, 7);
            out.add(loadRun("before(index)", n, seconds, true));
            out.add(loadRun("after", n, seconds, false));
            write("results/load_test.csv", out);
        }
        write("results/load_test.csv", out);
    }

    static String loadRun(String mode, int n, int seconds, boolean before) throws Exception {
        List<long[]> ws;
        try (Connection c = conn()) { ws = waiterSeqs(c); }
        double rate = before ? n / 3.0 : n / 20.0;
        int threads = 32;
        BlockingQueue<Connection> pool = new ArrayBlockingQueue<>(threads + 1);
        for (int i = 0; i < threads + 1; i++) pool.add(conn());

        ConcurrentLinkedQueue<Double> lat = new ConcurrentLinkedQueue<>();
        AtomicInteger done = new AtomicInteger();
        AtomicInteger inflight = new AtomicInteger();
        AtomicInteger maxBacklog = new AtomicInteger();
        java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newFixedThreadPool(threads);
        AtomicBoolean stop = new AtomicBoolean();

        // 개선 후: 5초마다 일괄 조회 (전용 연결)
        Thread batch = null;
        if (!before) {
            Connection bc = pool.take();
            batch = new Thread(() -> {
                try {
                    while (!stop.get()) {
                        long s = System.nanoTime();
                        IdealPairMatcher.match(loadWaiters(bc), loadExcluded(bc), CFG, new Random());
                        long left = 5000 - (System.nanoTime() - s) / 1_000_000;
                        if (left > 0) Thread.sleep(left);
                    }
                } catch (Exception e) { /* 종료 */ }
            });
        }

        long cpu0 = postgresCpuTicks();
        long t0 = System.nanoTime();
        if (batch != null) batch.start();
        long intervalNs = (long) (1e9 / rate);
        long sent = 0;
        Random rnd = new Random(5);
        long end = t0 + seconds * 1_000_000_000L;
        for (long due = t0; due < end; due += intervalNs) {
            long sleep = due - System.nanoTime();
            if (sleep > 0) TimeUnit.NANOSECONDS.sleep(sleep);
            final long dueAt = due;
            long[] w = ws.get(rnd.nextInt(ws.size()));
            sent++;
            maxBacklog.accumulateAndGet(inflight.incrementAndGet(), Math::max);
            ex.submit(() -> {
                Connection c = null;
                try {
                    c = pool.take();
                    if (before) {
                        runBefore(c, w[0], w[1]);
                    }
                    try (Statement st = c.createStatement();
                         ResultSet rs = st.executeQuery(sqlStatus.replace("${me}", Long.toString(w[0])))) {
                        rs.next();
                    }
                    lat.add((System.nanoTime() - dueAt) / 1e6);
                    done.incrementAndGet();
                } catch (Exception e) {
                    // 무시
                } finally {
                    if (c != null) pool.add(c);
                    inflight.decrementAndGet();
                }
            });
        }
        // 보내기는 끝 → 측정 구간 종료 시점의 CPU (밀린 요청은 기다리지 않고 버림)
        long elapsedNs = System.nanoTime() - t0;
        long cpu1 = postgresCpuTicks();
        stop.set(true);
        ex.shutdownNow();
        ex.awaitTermination(60, TimeUnit.SECONDS);
        if (batch != null) { batch.interrupt(); batch.join(10_000); }
        for (Connection c : pool) c.close();

        double secs = elapsedNs / 1e9;
        double cores = (cpu1 - cpu0) / (double) CLK_TCK / secs;
        double[] l = lat.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        String row = String.format(Locale.ROOT, "%s,%d,%.1f,%d,%d,%.1f,%.3f,%.1f,%.1f,%.1f,%.1f,%d",
                mode, n, rate, sent, done.get(), done.get() / secs, cores, cores / 4 * 100,
                pct(l, 50), pct(l, 95), pct(l, 99), maxBacklog.get());
        log("load %s", row);
        Thread.sleep(3000);   // 다음 측정 전에 DB 진정
        return row;
    }

    static final long CLK_TCK = 100;

    // postgres 프로세스 전체의 CPU 사용 시간(utime + stime, 틱)
    static long postgresCpuTicks() throws Exception {
        long sum = 0;
        try (var s = Files.list(Path.of("/proc"))) {
            for (Path p : (Iterable<Path>) s::iterator) {
                String name = p.getFileName().toString();
                if (!name.chars().allMatch(Character::isDigit)) continue;
                try {
                    String comm = Files.readString(p.resolve("comm")).trim();
                    if (!comm.startsWith("postgres")) continue;
                    String stat = Files.readString(p.resolve("stat"));
                    String[] f = stat.substring(stat.lastIndexOf(')') + 2).split(" ");
                    sum += Long.parseLong(f[11]) + Long.parseLong(f[12]);   // utime, stime
                } catch (Exception e) { /* 사라진 프로세스 */ }
            }
        }
        return sum;
    }

    // =========================================================
    // 4) 동일성 확인: 같은 대기자에 대해 SQL이 계산한 후보·점수와 Java가 계산한 후보·점수가 같은지
    // =========================================================
    static void equivalence(Connection c) throws Exception {
        setQueue(c, 2000, 11);
        List<IdealWaiterDTO> ws = loadWaiters(c);
        Set<Long> ex = loadExcluded(c);
        Map<Integer, IdealScoreCalculator.Member> members = new HashMap<>();
        Map<Integer, IdealWaiterDTO> bySeq = new HashMap<>();
        for (IdealWaiterDTO w : ws) {
            members.put(w.getMemberSeq(), new IdealScoreCalculator.Member(w, CFG));
            bySeq.put(w.getMemberSeq(), w);
        }
        List<IdealWaiterDTO> sample = new ArrayList<>(ws);
        Collections.shuffle(sample, new Random(9));
        sample = sample.subList(0, 100);

        long sqlPairs = 0, javaPairs = 0, setMismatch = 0, scoreMismatch = 0, thresholdMismatch = 0;
        double maxDiff = 0;
        for (IdealWaiterDTO me : sample) {
            // SQL: 기준점·LIMIT 없이 모든 후보와 점수
            String sql = sqlBefore.replace("${me}", me.getMemberSeq().toString())
                    .replace("${waited}", me.getWaitedSec().toString())
                    .replace("${filter}", "").replace("${limit}", "");
            Map<Integer, double[]> fromSql = new HashMap<>();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    fromSql.put(rs.getInt(1), new double[] {rs.getDouble(2), rs.getDouble(3), rs.getDouble(4)});
                }
            }
            // Java
            IdealScoreCalculator.Member mm = members.get(me.getMemberSeq());
            Map<Integer, double[]> fromJava = new HashMap<>();
            for (IdealWaiterDTO o : ws) {
                if (o == me) continue;
                IdealScoreCalculator.Member om = members.get(o.getMemberSeq());
                if (!IdealScoreCalculator.canPair(mm, om)) continue;
                if (ex.contains(IdealPairMatcher.key(me.getMemberSeq(), o.getMemberSeq()))) continue;
                double ab = IdealScoreCalculator.score(mm, om), ba = IdealScoreCalculator.score(om, mm);
                fromJava.put(o.getMemberSeq(), new double[] {IdealScoreCalculator.round2(ab), IdealScoreCalculator.round2(ba),
                        IdealScoreCalculator.round2(IdealScoreCalculator.mutual(ab, ba))});
            }
            sqlPairs += fromSql.size();
            javaPairs += fromJava.size();
            if (!fromSql.keySet().equals(fromJava.keySet())) {
                Set<Integer> diff = new HashSet<>(fromSql.keySet());
                diff.removeAll(fromJava.keySet());
                Set<Integer> diff2 = new HashSet<>(fromJava.keySet());
                diff2.removeAll(fromSql.keySet());
                setMismatch += diff.size() + diff2.size();
            }
            for (var e : fromSql.entrySet()) {
                double[] j = fromJava.get(e.getKey());
                if (j == null) continue;
                for (int k = 0; k < 3; k++) {
                    double d = Math.abs(j[k] - e.getValue()[k]);
                    maxDiff = Math.max(maxDiff, d);
                    if (d > 0.0000001) { scoreMismatch++; break; }
                }
            }
        }
        List<String> out = new ArrayList<>();
        out.add("sampled_members,queue_size,sql_candidate_pairs,java_candidate_pairs,candidate_set_mismatch,score_mismatch,max_abs_diff");
        out.add(String.format(Locale.ROOT, "%d,%d,%d,%d,%d,%d,%.6f", sample.size(), ws.size(), sqlPairs, javaPairs,
                setMismatch, scoreMismatch, maxDiff));
        write("results/equivalence.csv", out);
        log("equivalence %s", out.get(1));
    }

    // =========================================================
    // 5) 매칭 결과 비교 (같은 대기자, 같은 시점)
    //    개선 전 방식: 대기자들이 무작위 순서로 각자 검색 → 내 기준점 이상인 후보 중 최고점 1명을 데려감
    //    개선 후 방식: 전체 쌍을 점수 순으로 보고 짝지음 (IdealPairMatcher, 기준점은 LEAST(두 사람))
    // =========================================================
    static void quality(Connection c) throws Exception {
        List<String> out = new ArrayList<>();
        out.add("waiters,trials,before_pairs,after_pairs,before_avg_mutual,after_avg_mutual,before_pairs_ge80_pct,after_pairs_ge80_pct");
        for (int n : new int[] {100, 500, 1000, 2000}) {
            setQueue(c, n, 13);
            List<IdealWaiterDTO> ws = loadWaiters(c);
            Set<Long> ex = loadExcluded(c);
            int trials = 20;
            double bp = 0, ap = 0, bs = 0, as = 0, b80 = 0, a80 = 0;
            for (int t = 0; t < trials; t++) {
                List<Double> b = simulateBefore(ws, ex, new Random(t));
                List<IdealPairMatcher.Pair> a = IdealPairMatcher.match(ws, ex, CFG, new Random(t)).pairs();
                bp += b.size();
                ap += a.size();
                bs += b.stream().mapToDouble(Double::doubleValue).average().orElse(0);
                as += a.stream().mapToDouble(IdealPairMatcher.Pair::mutualScore).average().orElse(0);
                b80 += b.isEmpty() ? 0 : b.stream().filter(x -> x >= 80).count() * 100.0 / b.size();
                a80 += a.isEmpty() ? 0 : a.stream().filter(x -> x.mutualScore() >= 80).count() * 100.0 / a.size();
            }
            out.add(String.format(Locale.ROOT, "%d,%d,%.1f,%.1f,%.2f,%.2f,%.1f,%.1f", n, trials,
                    bp / trials, ap / trials, bs / trials, as / trials, b80 / trials, a80 / trials));
            log("quality %s", out.get(out.size() - 1));
        }
        write("results/quality.csv", out);
    }

    static List<Double> simulateBefore(List<IdealWaiterDTO> ws, Set<Long> ex, Random rnd) {
        int n = ws.size();
        IdealScoreCalculator.Member[] m = new IdealScoreCalculator.Member[n];
        for (int i = 0; i < n; i++) m[i] = new IdealScoreCalculator.Member(ws.get(i), CFG);
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        Collections.shuffle(Arrays.asList(order), rnd);
        boolean[] used = new boolean[n];
        List<Double> scores = new ArrayList<>();
        for (int i : order) {
            if (used[i]) continue;
            int th = IdealScoreCalculator.threshold(ws.get(i).getWaitedSec(), CFG);
            int best = -1;
            double bestScore = -1;
            for (int j = 0; j < n; j++) {
                if (j == i || used[j] || !IdealScoreCalculator.canPair(m[i], m[j])) continue;
                if (ex.contains(IdealPairMatcher.key(ws.get(i).getMemberSeq(), ws.get(j).getMemberSeq()))) continue;
                double mu = IdealScoreCalculator.mutual(IdealScoreCalculator.score(m[i], m[j]), IdealScoreCalculator.score(m[j], m[i]));
                if (mu < th) continue;
                double r = IdealScoreCalculator.round2(mu);
                if (r > bestScore || (r == bestScore && rnd.nextBoolean())) { bestScore = r; best = j; }
            }
            if (best >= 0) {
                used[i] = used[best] = true;
                scores.add(bestScore);
            }
        }
        return scores;
    }

    // =========================================================
    static Connection conn() throws SQLException {
        Connection c = DriverManager.getConnection(URL, USER, PASS);
        c.setAutoCommit(true);
        return c;
    }

    static void exec(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    static Integer intOrNull(ResultSet rs, String col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    static double median(double[] a) {
        double[] s = a.clone();
        Arrays.sort(s);
        return s.length % 2 == 1 ? s[s.length / 2] : (s[s.length / 2 - 1] + s[s.length / 2]) / 2;
    }

    static double pct(double[] sorted, double p) {
        if (sorted.length == 0) return Double.NaN;
        int i = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, i))];
    }

    static String read(String rel) throws Exception {
        return Files.readString(dir.resolve(rel));
    }

    static void write(String rel, List<String> lines) throws Exception {
        Files.write(dir.resolve(rel), lines);
    }

    static void log(String fmt, Object... args) {
        System.out.println(String.format(Locale.ROOT, fmt, args));
    }
}
