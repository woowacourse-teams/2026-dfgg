-- Build 전이 집계 검증용. 최근 패치 = {16.17}
-- 포지션 별칭(MID+MIDDLE, SUPPORT+UTILITY), 티어 범위 밖, 두 번 나온 아이템, 빈 순서, 미완료, 모르는 포지션을 섞는다.
DELETE FROM normalized_match_participants;

INSERT INTO normalized_match_participants (
    match_id, patch, queue_id, puuid, participant_id, champion_id, team_id, position, tier, win,
    final_core_item_ids, core_item_purchase_order, core_item_purchase_order_complete
) VALUES
    ('B1', '16.17', 420, 'b1', 1, 157, 100, 'MIDDLE',  'EMERALD', true,  '6673,3031,3036', '6673,3031,3036', true),
    ('B2', '16.15', 420, 'b2', 1, 157, 100, 'MID',     'EMERALD', false, '6673,3031',      '6673,3031',      true),
    ('B3', '16.17', 420, 'b3', 1, 157, 100, 'MIDDLE',  'GOLD',    true,  '6673,3072',      '6673,3072',      true),
    ('B4', '16.17', 420, 'b4', 1, 157, 100, 'MIDDLE',  'EMERALD', true,  '6673,3031,3072', '6673,3031,6673,3072', true),
    ('B5', '16.17', 420, 'b5', 1, 157, 100, 'TOP',     'EMERALD', true,  '6673,3153',      '6673,3153',      true),
    ('B6', '16.17', 420, 'b6', 1, 412, 100, 'UTILITY', 'EMERALD', true,  '3190,3109',      '3190,3109',      true),
    ('B7', '16.15', 420, 'b7', 1, 412, 100, 'SUPPORT', 'EMERALD', true,  '3190,3107',      '3190,3107',      true),
    ('B8', '16.17', 420, 'b8', 1, 157, 100, 'MIDDLE',  'EMERALD', true,  '',               '',               true),
    ('B9', '16.17', 420, 'b9', 1, 157, 100, 'MIDDLE',  'EMERALD', true,  '6673,3153',      '6673,3153',      false),
    ('B10', '16.17', 420, 'b10', 1, 157, 100, NULL,     'EMERALD', true,  '6673,3153',      '6673,3153',      true),
    ('B11', '16.17', 420, 'b11', 1, 157, 100, 'Invalid', 'EMERALD', true, '6673,3153',      '6673,3153',      true);
