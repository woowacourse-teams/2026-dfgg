-- 집계와 추천이 쓰는 최근 패치를 한 줄로 낸다(높은 패치부터 쉼표 구분). 앱의 GET /admin/serving-patch와 같은 모양이다.
SELECT coalesce(string_agg(patch, ',' ORDER BY split_part(patch, '.', 1)::int DESC, split_part(patch, '.', 2)::int DESC), '')
FROM recent_patches;
