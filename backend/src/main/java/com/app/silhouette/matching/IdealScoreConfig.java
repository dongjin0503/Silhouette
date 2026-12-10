package com.app.silhouette.matching;

// 이상형 점수 가중치와 기준점 설정 (SYS_MATCHING_CONFIG, 없으면 기본값)
// 필드 이름은 쿼리의 컬럼 별칭과 같게 맞춤
public class IdealScoreConfig {

    private int min_score = 70;      // 처음 기준점
    private int floor_score = 40;    // 기준점 최저
    private int relax_step = 10;     // 한 번에 내리는 점수
    private int relax_sec = 30;      // 기준점을 내리는 간격(초)

    private int w_height = 2;
    private int w_mbti = 1;
    private int w_smoking = 3;
    private int w_drinking = 2;
    private int w_military = 2;
    private int w_body = 2;

    public IdealScoreConfig() {
    }

    public int getMinScore() { return min_score; }
    public void setMinScore(int v) { this.min_score = v; }
    public int getFloorScore() { return floor_score; }
    public void setFloorScore(int v) { this.floor_score = v; }
    public int getRelaxStep() { return relax_step; }
    public void setRelaxStep(int v) { this.relax_step = v; }
    public int getRelaxSec() { return relax_sec; }
    public void setRelaxSec(int v) { this.relax_sec = v; }

    public int getWHeight() { return w_height; }
    public void setWHeight(int v) { this.w_height = v; }
    public int getWMbti() { return w_mbti; }
    public void setWMbti(int v) { this.w_mbti = v; }
    public int getWSmoking() { return w_smoking; }
    public void setWSmoking(int v) { this.w_smoking = v; }
    public int getWDrinking() { return w_drinking; }
    public void setWDrinking(int v) { this.w_drinking = v; }
    public int getWMilitary() { return w_military; }
    public void setWMilitary(int v) { this.w_military = v; }
    public int getWBody() { return w_body; }
    public void setWBody(int v) { this.w_body = v; }
}
