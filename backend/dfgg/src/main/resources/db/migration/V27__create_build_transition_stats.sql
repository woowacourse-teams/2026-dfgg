-- Build 전이 통계. 야간 집계가 normalized_match_participants에서 미리 세어 두고, 추천 요청은 기본 키 앞부분으로 몇 행만 읽는다.
-- 복제가 채우기 전까지 비어 있을 수 있다. 그동안 앱은 원본에서 직접 센다.

-- 구매 순서가 정확히 prefix인 판에서 다음에 산 아이템. prefix는 아이템 ID를 쉼표로 이은 값이고, 첫 아이템이면 ''이다.
CREATE TABLE champion_build_prefix_stats
(
    champion_id    INTEGER     NOT NULL,
    position       VARCHAR(16) NOT NULL,
    prefix         TEXT        NOT NULL,
    item_id        BIGINT      NOT NULL,
    support_all    INTEGER     NOT NULL,
    support_recent INTEGER     NOT NULL,
    CONSTRAINT champion_build_prefix_stats_pkey PRIMARY KEY (champion_id, position, prefix, item_id)
);

-- last_item_id 바로 다음에 산 아이템. 빌드 안 위치는 따지지 않는다.
CREATE TABLE champion_build_next_item_stats
(
    champion_id    INTEGER     NOT NULL,
    position       VARCHAR(16) NOT NULL,
    last_item_id   BIGINT      NOT NULL,
    item_id        BIGINT      NOT NULL,
    support_all    INTEGER     NOT NULL,
    support_recent INTEGER     NOT NULL,
    CONSTRAINT champion_build_next_item_stats_pkey PRIMARY KEY (champion_id, position, last_item_id, item_id)
);
