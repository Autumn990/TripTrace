-- 安全加固：为 trip_revision 补充外键级联删除，避免删除行程后残留孤儿修订版本
DELETE FROM trip_revision
WHERE trip_id NOT IN (SELECT id FROM trip);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'fk_trip_revision_trip'
    ) THEN
        ALTER TABLE trip_revision
            ADD CONSTRAINT fk_trip_revision_trip
            FOREIGN KEY (trip_id) REFERENCES trip(id) ON DELETE CASCADE;
    END IF;
END $$;
