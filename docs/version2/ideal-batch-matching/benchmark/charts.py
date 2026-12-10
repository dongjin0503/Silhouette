"""측정 결과(results/*.csv) → 보고서용 그림(../images/*.png)

실행: python3 charts.py   (matplotlib, Noto Sans CJK KR 글꼴 필요)
"""
import csv
import os

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib import font_manager
from matplotlib.ticker import FuncFormatter

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "images")
os.makedirs(OUT, exist_ok=True)

for f in font_manager.findSystemFonts():
    if "NotoSansCJK" in f:
        font_manager.fontManager.addfont(f)
plt.rcParams["font.family"] = "Noto Sans CJK JP"
plt.rcParams["axes.unicode_minus"] = False

# 범주 색 (순서 고정): 개선 전 / 개선 전+인덱스 / 개선 후
BLUE, ORANGE, AQUA, YELLOW = "#257de0", "#f47230", "#00b894", "#f2a600"
TEXT, TEXT2, GRID = "#191919", "#666666", "#e6e6e6"


def read(name):
    with open(os.path.join(HERE, "results", name), encoding="utf-8") as fh:
        return list(csv.DictReader(fh))


def style(ax):
    for s in ("top", "right"):
        ax.spines[s].set_visible(False)
    for s in ("left", "bottom"):
        ax.spines[s].set_color("#bbbbbb")
    ax.tick_params(colors=TEXT2, labelsize=11)
    ax.grid(axis="y", color=GRID, linewidth=0.8)
    ax.set_axisbelow(True)


def head(fig, title, sub):
    fig.text(0.06, 0.95, title, fontsize=18, fontweight="bold", color=TEXT, va="top")
    fig.text(0.06, 0.885, sub, fontsize=12, color=TEXT2, va="top")


def foot(fig, text):
    fig.text(0.01, 0.01, text, fontsize=9.5, color=TEXT2)


def fmt_pct(v):
    if v >= 100:
        return f"{v:,.0f}%"
    if v >= 10:
        return f"{v:.0f}%"
    if v >= 1:
        return f"{v:.1f}%"
    return f"{v:.2f}%" if v >= 0.01 else f"{v:.3f}%"


def bars(ax, groups, series, fmt, log=True, fs=9.5):
    """series: [(label, color, values)] → 묶음 막대 + 값 라벨"""
    n = len(series)
    width = 0.8 / n
    for k, (label, color, vals) in enumerate(series):
        xs = [i + (k - (n - 1) / 2) * width for i in range(len(groups))]
        ax.bar(xs, vals, width=width - 0.02, color=color, label=label, edgecolor="white", linewidth=1)
        for x, v in zip(xs, vals):
            ax.text(x, v * (1.12 if log else 1.0), fmt(v), ha="center", va="bottom", fontsize=fs, color=TEXT)
    ax.set_xticks(range(len(groups)))
    ax.set_xticklabels(groups)
    if log:
        ax.set_yscale("log")


model = read("load_model.csv")
times = read("query_time.csv")
groups = [f"{int(r['waiters']):,}명" for r in model]

# 1) DB 사용률 (4코어 기준)
fig, ax = plt.subplots(figsize=(13, 6.6))
fig.subplots_adjust(top=0.80, bottom=0.14, left=0.08, right=0.98)
style(ax)
bars(ax, groups, [
    ("개선 전 (현재 코드)", BLUE, [float(r["before_util_4core_pct"]) for r in model]),
    ("개선 전 + 인덱스", ORANGE, [float(r["before_index_util_4core_pct"]) for r in model]),
    ("개선 후 (일괄 매칭 + 인덱스)", AQUA, [float(r["after_util_4core_pct"]) for r in model]),
], fmt_pct, fs=8.5)
ax.axhline(100, color="#d64545", linestyle="--", linewidth=1.4, label="100% = 4코어 DB가 꽉 참 (넘으면 요청이 밀림)")
ax.set_ylim(0.03, 300000)
ax.yaxis.set_major_formatter(FuncFormatter(lambda v, _: f"{v:,.0f}%" if v >= 1 else f"{v:g}%"))
ax.set_xlabel("동시에 기다리는 사람 수", fontsize=12, color=TEXT)
ax.legend(frameon=False, fontsize=11, loc="upper left", bbox_to_anchor=(0, 1.0))
head(fig, "이상형 매칭: 대기자 수에 따른 DB 사용률", "4코어 DB 서버 기준, 1초 동안 매칭에 드는 DB 실행 시간 ÷ 4코어 (로그 눈금)")
foot(fig, "측정: PostgreSQL 16, 회원 10만 명 가상 데이터, 쿼리 1번 시간은 중앙값. 개선 전 = 3초마다 1인 1쿼리. 개선 후 = 5초마다 일괄 조회 2번 + 20초마다 상태 확인(PK).")
fig.savefig(os.path.join(OUT, "01_db_utilization.png"), dpi=160)
plt.close(fig)

# 2) 쿼리 1번 시간
fig, ax = plt.subplots(figsize=(13, 6.2))
fig.subplots_adjust(top=0.80, bottom=0.14, left=0.08, right=0.98)
style(ax)
ms = lambda v: f"{v:.1f}" if v < 10 else f"{v:.0f}"
bars(ax, groups, [
    ("개선 전: 후보 조회 1번 (1인)", BLUE, [float(r["before_ms"]) for r in times]),
    ("개선 전 + 인덱스", ORANGE, [float(r["before_index_ms"]) for r in times]),
    ("개선 후: 일괄 조회 1회 (전원)", AQUA, [float(r["batch_db_ms"]) for r in times]),
], ms)
ax.yaxis.set_major_formatter(FuncFormatter(lambda v, _: f"{v:,.0f}ms" if v >= 1 else f"{v:g}ms"))
ax.set_xlabel("동시에 기다리는 사람 수", fontsize=12, color=TEXT)
ax.legend(frameon=False, fontsize=11, loc="upper left")
head(fig, "DB 쿼리 1번 실행 시간", "개선 전은 대기자 1명분, 개선 후는 대기자 전원분을 한 번에 조회 (로그 눈금)")
foot(fig, "측정: PostgreSQL 16, 회원 10만 명 가상 데이터. 개선 전은 대기자 중 무작위 15명, 개선 후는 5회 실행의 중앙값.")
fig.savefig(os.path.join(OUT, "02_query_time.png"), dpi=160)
plt.close(fig)

# 3) 개선 후 일괄 매칭 1회 시간 (DB / 서버)
fig, ax = plt.subplots(figsize=(13, 6.2))
fig.subplots_adjust(top=0.80, bottom=0.14, left=0.08, right=0.98)
style(ax)
msu = lambda v: (f"{v/1000:.2f}초" if v >= 1000 else (f"{v:.1f}ms" if v < 10 else f"{v:.0f}ms"))
bars(ax, groups, [
    ("DB: 대기자·제외 관계 조회", AQUA, [float(r["batch_db_ms"]) for r in times]),
    ("서버(Java): 점수 계산 + 짝짓기", YELLOW, [float(r["java_calc_ms"]) for r in times]),
], msu)
ax.yaxis.set_major_formatter(FuncFormatter(lambda v, _: f"{v:,.0f}ms" if v >= 1 else f"{v:g}ms"))
ax.axhline(5000, color="#d64545", linestyle="--", linewidth=1.4, label="5초 = 실행 주기")
ax.set_ylim(1, 150000)
ax.set_xlabel("동시에 기다리는 사람 수", fontsize=12, color=TEXT)
ax.legend(frameon=False, fontsize=11, loc="upper left")
head(fig, "개선 후: 5초마다 한 번 일괄 매칭할 때 걸리는 시간", "DB는 거르기만 하고, 계산은 서버가 맡음 (로그 눈금)")
foot(fig, "측정: DB는 PostgreSQL 16, 계산은 백엔드의 IdealPairMatcher 코드 그대로 (Java 21, 단일 스레드). 각 5회 실행의 중앙값.")
fig.savefig(os.path.join(OUT, "03_batch_split.png"), dpi=160)
plt.close(fig)

# 4) 실제 부하 시험 (4코어 머신)
load = read("load_test.csv")
ns = sorted({int(r["waiters"]) for r in load})
lg = [f"{n:,}명" for n in ns]
pick = lambda mode, col: [float(next(r[col] for r in load if r["mode"] == mode and int(r["waiters"]) == n)) for n in ns]
fig, axes = plt.subplots(1, 2, figsize=(14, 6.2))
fig.subplots_adjust(top=0.78, bottom=0.14, left=0.07, right=0.98, wspace=0.22)
for ax in axes:
    style(ax)
b_cpu, a_cpu = pick("before(index)", "db_cpu_cores"), pick("after", "db_cpu_cores")
bars(axes[0], lg, [("개선 전 + 인덱스", ORANGE, b_cpu), ("개선 후", AQUA, a_cpu)],
     lambda v: f"{v:.2f}" if v >= 0.1 else f"{v:.3f}", log=False, fs=9)
axes[0].axhline(4, color="#d64545", linestyle="--", linewidth=1.4, label="4코어 = 이 머신의 최대치")
axes[0].set_ylim(0, 6.2)
axes[0].set_ylabel("코어", fontsize=11, color=TEXT2)
axes[0].set_title("DB 프로세스가 실제로 쓴 CPU", fontsize=13, color=TEXT, loc="left")
axes[0].set_xlabel("동시에 기다리는 사람 수", fontsize=11.5, color=TEXT)
axes[0].legend(frameon=False, fontsize=10.5, loc="upper left")
b_p95, a_p95 = pick("before(index)", "p95_ms"), pick("after", "p95_ms")
bars(axes[1], lg, [("개선 전 + 인덱스", ORANGE, b_p95), ("개선 후", AQUA, a_p95)],
     lambda v: (f"{v/1000:.1f}초" if v >= 1000 else f"{v:.0f}ms" if v >= 10 else f"{v:.1f}ms"))
axes[1].yaxis.set_major_formatter(FuncFormatter(lambda v, _: f"{v:,.0f}ms" if v >= 1 else f"{v:g}ms"))
axes[1].set_title("요청 응답 시간 (상위 5%, p95)", fontsize=13, color=TEXT, loc="left")
axes[1].set_xlabel("동시에 기다리는 사람 수", fontsize=11.5, color=TEXT)
head(fig, "실제 부하 시험: 대기자 수만큼 요청을 보냈을 때", "4코어 머신에서 개선 전은 3초마다 1인 1회(후보 조회 + 상태 조회), 개선 후는 20초마다 상태 조회 + 5초마다 일괄 조회")
foot(fig, "측정: PostgreSQL 16 (4코어 머신, 측정 프로그램과 같은 머신), 시나리오마다 20초. 응답 시간은 보내기로 한 시각부터 잼(밀려서 기다린 시간 포함). 오른쪽은 로그 눈금.")
fig.savefig(os.path.join(OUT, "04_load_test.png"), dpi=160)
plt.close(fig)

# 5) 매칭 결과 비교
q = read("quality.csv")
qg = [f"{int(r['waiters']):,}명" for r in q]
fig, axes = plt.subplots(1, 2, figsize=(14, 6.0))
fig.subplots_adjust(top=0.78, bottom=0.14, left=0.07, right=0.98, wspace=0.22)
for ax in axes:
    style(ax)
bars(axes[0], qg, [("개선 전 방식 (먼저 검색한 사람이 최고점 상대를 데려감)", BLUE, [float(r["before_avg_mutual"]) for r in q]),
                   ("개선 후 방식 (전체 쌍을 점수 순으로)", AQUA, [float(r["after_avg_mutual"]) for r in q])],
     lambda v: f"{v:.1f}", log=False)
axes[0].set_ylim(0, 115)
axes[0].set_title("성사된 쌍의 평균 상호 점수", fontsize=13, color=TEXT, loc="left")
axes[0].legend(frameon=False, fontsize=10, loc="upper left", bbox_to_anchor=(0, 1.0))
bars(axes[1], qg, [("개선 전 방식", BLUE, [float(r["before_pairs"]) for r in q]),
                   ("개선 후 방식", AQUA, [float(r["after_pairs"]) for r in q])],
     lambda v: f"{v:,.0f}", log=False)
axes[1].set_ylim(0, max(float(r["after_pairs"]) for r in q) * 1.18)
axes[1].set_title("성사된 쌍 수", fontsize=13, color=TEXT, loc="left")
for ax in axes:
    ax.set_xlabel("동시에 기다리는 사람 수", fontsize=11.5, color=TEXT)
head(fig, "같은 대기자로 매칭했을 때 결과 비교", "같은 시점의 같은 대기자에게 두 방식을 적용 (각 20회 평균)")
foot(fig, "개선 전 방식은 대기자들이 무작위 순서로 검색해 자기 기준점 이상인 최고점 상대를 데려가는 것을 재현. 점수 계산은 두 방식 모두 같은 코드.")
fig.savefig(os.path.join(OUT, "05_quality.png"), dpi=160)
plt.close(fig)

print("saved to", os.path.abspath(OUT))
