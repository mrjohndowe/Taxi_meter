create schema if not exists extensions;
create extension if not exists pgcrypto with schema extensions;

create table if not exists public.dispatch_drivers (
    id uuid primary key default gen_random_uuid(),
    owner_id uuid not null references auth.users(id) on delete cascade,
    name text not null check (char_length(name) between 1 and 80),
    vehicle text not null default '' check (char_length(vehicle) <= 40),
    token_hash bytea not null unique,
    status text not null default 'offline' check (status in ('available', 'on_hire', 'offline')),
    latitude double precision check (latitude between -90 and 90),
    longitude double precision check (longitude between -180 and 180),
    accuracy_m double precision check (accuracy_m between 0 and 1000),
    updated_at timestamptz,
    check ((status = 'offline' and latitude is null and longitude is null and accuracy_m is null)
        or (status in ('available', 'on_hire') and latitude is not null and longitude is not null and accuracy_m is not null))
);
create index if not exists dispatch_drivers_owner_idx on public.dispatch_drivers(owner_id);

alter table public.dispatch_drivers enable row level security;
revoke all on public.dispatch_drivers from public, anon, authenticated;
grant select (id, name, vehicle, status, latitude, longitude, accuracy_m, updated_at)
    on public.dispatch_drivers to authenticated;
grant delete on public.dispatch_drivers to authenticated;

drop policy if exists dispatch_read_own_fleet on public.dispatch_drivers;
create policy dispatch_read_own_fleet on public.dispatch_drivers
    for select to authenticated using (owner_id = (select auth.uid()));
drop policy if exists dispatch_remove_own_driver on public.dispatch_drivers;
create policy dispatch_remove_own_driver on public.dispatch_drivers
    for delete to authenticated using (owner_id = (select auth.uid()));

create or replace function public.provision_dispatch_driver(p_name text, p_vehicle text, p_token text)
returns uuid
language plpgsql
security definer
set search_path = ''
as $$
declare
    driver_id uuid;
    owner uuid := auth.uid();
begin
    if owner is null then
        raise exception 'Sign in as a dispatcher.' using errcode = '42501';
    end if;
    if p_token is null or p_token !~ '^[0-9a-f]{64}$' then
        raise exception 'Invalid driver key.' using errcode = '22023';
    end if;
    insert into public.dispatch_drivers(owner_id, name, vehicle, token_hash)
    values (owner, btrim(p_name), btrim(p_vehicle), extensions.digest(p_token, 'sha256'))
    returning id into driver_id;
    return driver_id;
end;
$$;

create or replace function public.report_dispatch_location(
    p_token text, p_status text, p_latitude double precision, p_longitude double precision, p_accuracy_m double precision
)
returns boolean
language plpgsql
security definer
set search_path = ''
as $$
begin
    if p_token is null or p_token !~ '^[0-9a-f]{64}$' then
        return false;
    end if;
    if p_status = 'offline' then
        p_latitude := null;
        p_longitude := null;
        p_accuracy_m := null;
    end if;
    update public.dispatch_drivers
    set status = p_status, latitude = p_latitude, longitude = p_longitude,
        accuracy_m = p_accuracy_m, updated_at = now()
    where token_hash = extensions.digest(p_token, 'sha256');
    return found;
end;
$$;

revoke all on function public.provision_dispatch_driver(text, text, text) from public, anon, authenticated;
grant execute on function public.provision_dispatch_driver(text, text, text) to authenticated;
revoke all on function public.report_dispatch_location(text, text, double precision, double precision, double precision)
    from public, anon, authenticated;
grant execute on function public.report_dispatch_location(text, text, double precision, double precision, double precision)
    to anon, authenticated;
