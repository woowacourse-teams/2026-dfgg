-- 서빙 데이터 버전. 복제(replicate.sh)가 테이블을 바꿔 끼우는 트랜잭션에서 올리고 pg_notify('data_version')로 알린다.
-- 앱은 이 값이 바뀌면 Build 전이 캐시 세대를 바꾼다. 대상 DB마다 따로 올라가므로 복제하지 않는다(exclude).
CREATE TABLE data_version
(
    name       VARCHAR(50) PRIMARY KEY,
    version    BIGINT      NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO data_version (name, version) VALUES ('serving_stats', 0);
