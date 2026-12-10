-- 이상형 매칭 부하 측정용 스키마 (PostgreSQL 16)
-- database/schema.sql(Oracle)에서 매칭에 쓰는 테이블·제약·인덱스만 같은 구조로 옮김
DROP TABLE IF EXISTS member, member_profile, ideal_type, match_queue, member_block,
    member_friend, ideal_matching, sys_matching_config CASCADE;

CREATE TABLE member (
    member_seq    integer PRIMARY KEY,
    login_id      varchar(30) NOT NULL UNIQUE,
    gender        varchar(10) NOT NULL,
    birth_date    date NOT NULL,
    member_status varchar(20) NOT NULL
);
CREATE TABLE member_profile (
    member_profile_seq integer PRIMARY KEY,
    member_seq         integer NOT NULL UNIQUE,
    mbti               varchar(10) NOT NULL,
    height             integer NOT NULL,
    drinking           varchar(50) NOT NULL,
    smoking            varchar(50) NOT NULL,
    military_status    varchar(50),
    body_type          varchar(200)
);
CREATE TABLE ideal_type (
    ideal_type_seq integer PRIMARY KEY,
    login_id       varchar(50) NOT NULL,          -- Oracle 원본과 같이 인덱스 없음
    age_min integer, age_max integer, min_height integer, max_height integer,
    body_type varchar(100), mbti_pref varchar(100), smoking_pref varchar(20),
    drinking_pref varchar(20), military_pref varchar(100)
);
CREATE TABLE match_queue (
    member_seq   integer PRIMARY KEY,
    match_type   varchar(10) NOT NULL,
    status       varchar(10) NOT NULL,
    requested_at timestamp(3) NOT NULL DEFAULT now()
);
CREATE TABLE member_block (
    member_block_seq   integer PRIMARY KEY,
    member_seq         integer NOT NULL,
    blocked_member_seq integer NOT NULL,
    UNIQUE (member_seq, blocked_member_seq)
);
CREATE TABLE member_friend (
    member_friend_seq integer PRIMARY KEY,
    member_seq        integer NOT NULL,
    friend_member_seq integer NOT NULL,
    friend_status     varchar(20) NOT NULL,
    UNIQUE (member_seq, friend_member_seq)
);
CREATE TABLE ideal_matching (
    ideal_matching_seq integer PRIMARY KEY,
    member_seq_1 integer NOT NULL,
    member_seq_2 integer NOT NULL,
    matched_at   timestamp(3) NOT NULL
);
CREATE INDEX ix_ideal_matching_m1 ON ideal_matching (member_seq_1, matched_at);
CREATE INDEX ix_ideal_matching_m2 ON ideal_matching (member_seq_2, matched_at);
CREATE INDEX idx_ideal_matching_at ON ideal_matching (matched_at);
CREATE TABLE sys_matching_config (
    config_key   varchar(50) PRIMARY KEY,
    config_value varchar(100) NOT NULL
);
