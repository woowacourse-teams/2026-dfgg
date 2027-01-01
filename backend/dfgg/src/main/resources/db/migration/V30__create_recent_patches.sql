-- 집계와 추천이 함께 쓰는 최근 패치 목록. main에서 prune-old-patches.sh가 경기가 충분히 모인 패치만 골라 매일 다시 쓴다.
-- 통계와 함께 prod로 복제한다(replicate). 비어 있으면 앱이 참가자 테이블의 패치에서 고른다.
CREATE TABLE recent_patches
(
    patch VARCHAR(16) PRIMARY KEY
);
