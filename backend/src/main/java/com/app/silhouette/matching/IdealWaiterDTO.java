package com.app.silhouette.matching;

// 일괄 매칭용: 대기 중인 회원 1명의 정보 (기본 정보 + 내 프로필 + 내 이상형)
// 필드 이름은 쿼리의 컬럼 별칭과 같게 맞춤 (MyBatis가 필드에 바로 채움)
public class IdealWaiterDTO {

    // ----- 기본 정보 -----
    private Integer member_seq;
    private String login_id;           // 매칭 결과 알림 주소(/sub/user/{loginId}/match)에 사용
    private String gender;
    private Integer age;
    private Long waited_sec;           // MATCH_QUEUE.REQUESTED_AT 기준 대기 시간(초)

    // ----- 내 프로필 (상대가 나를 평가할 때 사용) -----
    private Integer height;
    private String mbti;
    private String smoking;
    private String drinking;
    private String military_status;
    private String body_type;

    // ----- 내 이상형 (내가 상대를 평가할 때 사용, 입력 안 했으면 전부 null) -----
    private Integer age_min;
    private Integer age_max;
    private Integer min_height;
    private Integer max_height;
    private String mbti_pref;
    private String smoking_pref;
    private String drinking_pref;
    private String military_pref;
    private String body_type_pref;

    public IdealWaiterDTO() {
    }

    public Integer getMemberSeq() { return member_seq; }
    public void setMemberSeq(Integer v) { this.member_seq = v; }
    public String getLoginId() { return login_id; }
    public void setLoginId(String v) { this.login_id = v; }
    public String getGender() { return gender; }
    public void setGender(String v) { this.gender = v; }
    public Integer getAge() { return age; }
    public void setAge(Integer v) { this.age = v; }
    public Long getWaitedSec() { return waited_sec; }
    public void setWaitedSec(Long v) { this.waited_sec = v; }

    public Integer getHeight() { return height; }
    public void setHeight(Integer v) { this.height = v; }
    public String getMbti() { return mbti; }
    public void setMbti(String v) { this.mbti = v; }
    public String getSmoking() { return smoking; }
    public void setSmoking(String v) { this.smoking = v; }
    public String getDrinking() { return drinking; }
    public void setDrinking(String v) { this.drinking = v; }
    public String getMilitaryStatus() { return military_status; }
    public void setMilitaryStatus(String v) { this.military_status = v; }
    public String getBodyType() { return body_type; }
    public void setBodyType(String v) { this.body_type = v; }

    public Integer getAgeMin() { return age_min; }
    public void setAgeMin(Integer v) { this.age_min = v; }
    public Integer getAgeMax() { return age_max; }
    public void setAgeMax(Integer v) { this.age_max = v; }
    public Integer getMinHeight() { return min_height; }
    public void setMinHeight(Integer v) { this.min_height = v; }
    public Integer getMaxHeight() { return max_height; }
    public void setMaxHeight(Integer v) { this.max_height = v; }
    public String getMbtiPref() { return mbti_pref; }
    public void setMbtiPref(String v) { this.mbti_pref = v; }
    public String getSmokingPref() { return smoking_pref; }
    public void setSmokingPref(String v) { this.smoking_pref = v; }
    public String getDrinkingPref() { return drinking_pref; }
    public void setDrinkingPref(String v) { this.drinking_pref = v; }
    public String getMilitaryPref() { return military_pref; }
    public void setMilitaryPref(String v) { this.military_pref = v; }
    public String getBodyTypePref() { return body_type_pref; }
    public void setBodyTypePref(String v) { this.body_type_pref = v; }
}
