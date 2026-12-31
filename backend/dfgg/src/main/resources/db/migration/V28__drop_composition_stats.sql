-- v1, v2 추천이 읽던 조합 통계와 그 집계 완료 표시를 지운다. 읽고 쓰는 코드는 같은 배포에서 없어진다(#383).
--
-- 외래 키로 가리키던 champions, items도 잠깐 잠근다. 잠금을 5초 안에 얻지 못하면 추천 조회를 막는 대신
-- 배포가 실패하게 한다. 다시 배포하면 처음부터 실행된다.
SET LOCAL lock_timeout = '5s';

DROP TABLE composition_stats_samples;
DROP TABLE composition_stats_items;
DROP TABLE composition_stats;
DROP TABLE stats_aggregation_completions;
