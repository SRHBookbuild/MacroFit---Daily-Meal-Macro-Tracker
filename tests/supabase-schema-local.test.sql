-- Standalone regression harness for a disposable PostgreSQL database only.
-- Minimal Supabase Auth shim: no deployment access, accounts, or journal data.
\set ON_ERROR_STOP on
begin;
create role anon nologin;
create role authenticated nologin;
create schema auth;
create table auth.users (id uuid primary key);
create function auth.uid() returns uuid language sql stable
as $$ select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid $$;
grant usage on schema auth to authenticated;
insert into auth.users (id) values
  ('00000000-0000-4000-8000-000000000001'),
  ('00000000-0000-4000-8000-000000000002');
\ir ../supabase-schema.sql

do $$
begin
  if has_table_privilege('anon', 'public.macrofit_journals', 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER') then
    raise exception 'Anonymous role has unexpected journal privileges';
  end if;
  if has_table_privilege('authenticated', 'public.macrofit_journals', 'DELETE,TRUNCATE,REFERENCES,TRIGGER') then
    raise exception 'Authenticated role has grants beyond the client contract';
  end if;
end $$;

set local role authenticated;
set local request.jwt.claim.sub = '00000000-0000-4000-8000-000000000001';
insert into public.macrofit_journals (user_id, journal) values
  (auth.uid(), '{"days":{},"customFoods":[]}')
on conflict (user_id) do update set journal = excluded.journal, updated_at = now();
set local request.jwt.claim.sub = '00000000-0000-4000-8000-000000000002';
insert into public.macrofit_journals (user_id, journal) values
  (auth.uid(), '{"days":{},"customFoods":[]}')
on conflict (user_id) do update set journal = excluded.journal, updated_at = now();

do $$
begin
  if (select count(*) from public.macrofit_journals) <> 1
     or not exists (select 1 from public.macrofit_journals where user_id = auth.uid()) then
    raise exception 'Expected one journal for fixture account 2';
  end if;
end $$;
set local request.jwt.claim.sub = '00000000-0000-4000-8000-000000000001';
insert into public.macrofit_journals (user_id, journal) values
  (auth.uid(), '{"days":{"2026-01-01":{"breakfast":[]}},"customFoods":[]}')
on conflict (user_id) do update set journal = excluded.journal, updated_at = now();

do $$
begin
  if (select count(*) from public.macrofit_journals) <> 1
     or not exists (select 1 from public.macrofit_journals
                    where user_id = auth.uid() and journal->'days' ? '2026-01-01') then
    raise exception 'Expected updated journal for fixture account 1';
  end if;
end $$;
rollback;
