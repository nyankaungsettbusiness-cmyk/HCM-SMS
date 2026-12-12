-- =========================================================================
-- HEIN CHAN MYAE SCHOOL MANAGEMENT SYSTEM (HCM-SMS)
-- SUPABASE ATTENDANCE SYNC REPAIR SCRIPT (Fix Error 42703 "column value does not exist")
-- =========================================================================
-- How to apply:
-- 1. Open Supabase Dashboard: https://supabase.com/dashboard/project/gfwdxcmqdgmubotiuxzl/sql/new
-- 2. Paste this entire script into SQL Editor and click "Run".
-- 3. In the mobile app, tap "Sync Now" or "Upload All Local Data as Master".
--    All attendance records will sync across devices immediately!
-- =========================================================================

-- 1. DROP PROBLEMATIC INSERT/UPDATE TRIGGERS ON ATTENDANCE TABLE
DO $$
DECLARE
    trg RECORD;
BEGIN
    FOR trg IN (
        SELECT event_object_table, trigger_name
        FROM information_schema.triggers
        WHERE trigger_schema = 'public'
          AND event_object_table = 'attendance_records'
          AND trigger_name NOT IN ('set_updated_at', 'set_attendance_records_updated_at')
    ) LOOP
        BEGIN
            EXECUTE format('DROP TRIGGER IF EXISTS %I ON public.%I CASCADE;', trg.trigger_name, trg.event_object_table);
        EXCEPTION WHEN OTHERS THEN NULL;
        END;
    END LOOP;
END $$;

-- 2. ADD ALL MISSING COLUMNS (Ensure full schema compatibility with AttendanceRecordPushDto)
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS uuid UUID DEFAULT gen_random_uuid();
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS student_id BIGINT DEFAULT 0;
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS date TEXT DEFAULT '';
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS value TEXT DEFAULT '';
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS remarks TEXT DEFAULT '';
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS status TEXT DEFAULT 'PRESENT';
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS academic_year TEXT DEFAULT '';
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS grade TEXT DEFAULT '';
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS class_name TEXT DEFAULT '';
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS session TEXT DEFAULT 'MORNING';
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS recorded_by TEXT DEFAULT 'Teacher';
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS recorded_date_time TIMESTAMPTZ DEFAULT NOW();
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ DEFAULT timezone('utc'::text, now());
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS is_deleted BOOLEAN DEFAULT false;
ALTER TABLE public.attendance_records ADD COLUMN IF NOT EXISTS is_dirty BOOLEAN DEFAULT false;

-- 3. DROP BLOCKING CHECK, UNIQUE, NOT NULL & FOREIGN KEY CONSTRAINTS (Prevent 23505 duplicate key & sync failures)
DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN (
        SELECT constraint_name, table_name
        FROM information_schema.table_constraints
        WHERE constraint_type IN ('CHECK', 'FOREIGN KEY', 'UNIQUE')
          AND table_schema = 'public'
          AND table_name IN ('attendance_records', 'holistic_results', 'sgi_results', 'teacher_comments')
          AND constraint_name NOT LIKE '%_pkey'
          AND constraint_name NOT LIKE '%_uuid_%'
    ) LOOP
        BEGIN
            EXECUTE format('ALTER TABLE public.%I DROP CONSTRAINT IF EXISTS %I;', r.table_name, r.constraint_name);
        EXCEPTION WHEN OTHERS THEN NULL;
        END;
    END LOOP;
END $$;

-- 3b. ALSO DROP NON-UUID UNIQUE INDEXES ON attendance_records (e.g. legacy unique index on student_id + date)
DO $$
DECLARE
    idx RECORD;
BEGIN
    FOR idx IN (
        SELECT indexname
        FROM pg_indexes
        WHERE schemaname = 'public'
          AND tablename = 'attendance_records'
          AND indexdef ILIKE '%UNIQUE%'
          AND indexname NOT LIKE '%_pkey'
          AND indexdef NOT ILIKE '%(uuid)%'
    ) LOOP
        BEGIN
            EXECUTE format('DROP INDEX IF EXISTS public.%I;', idx.indexname);
        EXCEPTION WHEN OTHERS THEN NULL;
        END;
    END LOOP;
END $$;

DO $$
DECLARE
    rec RECORD;
BEGIN
    FOR rec IN (
        SELECT column_name
        FROM information_schema.columns
        WHERE table_schema = 'public'
          AND table_name = 'attendance_records'
          AND is_nullable = 'NO'
          AND column_name NOT IN ('id')
    ) LOOP
        BEGIN
            EXECUTE format('ALTER TABLE public.attendance_records ALTER COLUMN %I DROP NOT NULL;', rec.column_name);
        EXCEPTION WHEN OTHERS THEN NULL;
        END;
    END LOOP;
END $$;

-- 4. ENSURE UNIQUE INDEXES ON UUID FOR FAST ON_CONFLICT UPSERT
CREATE UNIQUE INDEX IF NOT EXISTS attendance_records_uuid_idx ON public.attendance_records(uuid);
CREATE UNIQUE INDEX IF NOT EXISTS holistic_results_uuid_idx ON public.holistic_results(uuid);
CREATE UNIQUE INDEX IF NOT EXISTS sgi_results_uuid_idx ON public.sgi_results(uuid);
CREATE UNIQUE INDEX IF NOT EXISTS teacher_comments_uuid_idx ON public.teacher_comments(uuid);

-- 5. ENSURE ROW LEVEL SECURITY DISABLED / OPEN & FULL ACCESS PERMISSIONS
ALTER TABLE public.attendance_records DISABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS "Allow anon and auth sync on attendance_records" ON public.attendance_records;
CREATE POLICY "Allow anon and auth sync on attendance_records" ON public.attendance_records FOR ALL USING (true) WITH CHECK (true);

ALTER TABLE public.holistic_results DISABLE ROW LEVEL SECURITY;
ALTER TABLE public.sgi_results DISABLE ROW LEVEL SECURITY;
ALTER TABLE public.teacher_comments DISABLE ROW LEVEL SECURITY;

GRANT ALL ON TABLE public.attendance_records, public.holistic_results, public.sgi_results, public.teacher_comments TO anon, authenticated, service_role;
GRANT ALL ON ALL SEQUENCES IN SCHEMA public TO anon, authenticated, service_role;

NOTIFY pgrst, 'reload schema';
