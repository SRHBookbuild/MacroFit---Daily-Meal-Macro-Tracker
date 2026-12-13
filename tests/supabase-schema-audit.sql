-- Read-only metadata audit. No access to journal rows or user records.
select c.relrowsecurity as row_security_enabled, c.relforcerowsecurity as force_row_security
from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public' and c.relname = 'macrofit_journals';

select column_name, data_type, is_nullable, column_default
from information_schema.columns
where table_schema = 'public' and table_name = 'macrofit_journals'
order by ordinal_position;

select conname, pg_get_constraintdef(oid, true) as definition
from pg_catalog.pg_constraint
where conrelid = to_regclass('public.macrofit_journals') and contype in ('p','f');

select policyname, permissive, roles, cmd, qual, with_check
from pg_catalog.pg_policies
where schemaname = 'public' and tablename = 'macrofit_journals'
order by policyname;

select role_name, permission,
       has_table_privilege(role_name::name, 'public.macrofit_journals', permission) as granted
from unnest(array['anon','authenticated']) as r(role_name)
cross join unnest(array['SELECT','INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER']) as p(permission)
order by role_name, permission;
