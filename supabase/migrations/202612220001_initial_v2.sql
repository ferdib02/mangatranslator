-- Manga Translator 2.0 initial schema.
-- Supabase Auth owns identities; never store passwords or provider API keys here.

create table if not exists public.profiles (
  id uuid primary key references auth.users(id) on delete cascade,
  display_name text,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table if not exists public.translation_usage (
  id bigint generated always as identity primary key,
  user_id uuid not null references auth.users(id) on delete cascade,
  provider text not null,
  character_count integer not null check (character_count > 0),
  created_at timestamptz not null default now()
);

create index if not exists translation_usage_user_created_idx
  on public.translation_usage(user_id, created_at desc);

alter table public.profiles enable row level security;
alter table public.translation_usage enable row level security;

create policy "Users can read their own profile"
  on public.profiles for select
  to authenticated
  using (auth.uid() = id);

create policy "Users can insert their own profile"
  on public.profiles for insert
  to authenticated
  with check (auth.uid() = id);

create policy "Users can update their own profile"
  on public.profiles for update
  to authenticated
  using (auth.uid() = id)
  with check (auth.uid() = id);

-- Usage rows are written by trusted server code only.
create policy "Users can read their own usage"
  on public.translation_usage for select
  to authenticated
  using (auth.uid() = user_id);

-- Create a profile automatically when a new Auth user is created.
create or replace function public.handle_new_user()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  insert into public.profiles (id, display_name)
  values (new.id, coalesce(new.raw_user_meta_data ->> 'name', ''))
  on conflict (id) do nothing;
  return new;
end;
$$;

drop trigger if exists on_auth_user_created on auth.users;
create trigger on_auth_user_created
  after insert on auth.users
  for each row execute procedure public.handle_new_user();

-- No client INSERT/UPDATE/DELETE policy exists for usage: only trusted server
-- code using the service role may record usage. Never expose that key to Android.
