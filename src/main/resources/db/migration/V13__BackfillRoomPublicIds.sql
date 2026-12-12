ALTER TABLE ROOMS
    ADD COLUMN legacy_url_id BIGINT;

UPDATE ROOMS
SET legacy_url_id = id
WHERE legacy_url_id IS NULL;

UPDATE ROOMS
SET public_id = CAST(RANDOM_UUID() AS VARCHAR(36))
WHERE public_id IS NULL;

ALTER TABLE ROOMS
    ALTER COLUMN public_id SET NOT NULL;
ALTER TABLE ROOMS
    ADD CONSTRAINT uq_rooms_legacy_url_id UNIQUE (legacy_url_id);
