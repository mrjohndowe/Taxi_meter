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
alter table public.dispatch_drivers alter column token_hash drop not null;
alter table public.dispatch_drivers add column if not exists key_updated_at timestamptz;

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
    insert into public.dispatch_drivers(owner_id, name, vehicle, token_hash, key_updated_at)
    values (owner, btrim(p_name), btrim(p_vehicle), extensions.digest(p_token, 'sha256'), now())
    returning id into driver_id;
    return driver_id;
end;
$$;

create or replace function public.list_dispatch_driver_keys()
returns table(id uuid, name text, vehicle text, active boolean, key_updated_at timestamptz)
language sql stable security definer set search_path = '' as $$
    select d.id, d.name, d.vehicle, d.token_hash is not null, d.key_updated_at
    from public.dispatch_drivers d where d.owner_id = (select auth.uid())
    order by lower(d.name), d.id;
$$;

create or replace function public.set_dispatch_driver_key(p_driver_id uuid, p_token text)
returns void language plpgsql security definer set search_path = '' as $$
begin
    if p_token is not null and p_token !~ '^[0-9a-f]{64}$' then
        raise exception 'Invalid driver key.' using errcode = '22023';
    end if;
    update public.dispatch_drivers
    set token_hash = extensions.digest(p_token, 'sha256'), key_updated_at = now(),
        status = 'offline', latitude = null, longitude = null, accuracy_m = null, updated_at = now()
    where id = p_driver_id and owner_id = (select auth.uid());
    if not found then
        raise exception 'Choose a driver from your fleet.' using errcode = '42501';
    end if;
end;
$$;

revoke all on function public.list_dispatch_driver_keys(), public.set_dispatch_driver_key(uuid,text) from public, anon, authenticated;
grant execute on function public.list_dispatch_driver_keys(), public.set_dispatch_driver_key(uuid,text) to authenticated;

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

create table if not exists public.dispatch_bookings (
    id uuid primary key,
    driver_id uuid not null references public.dispatch_drivers(id) on delete cascade,
    customer text not null check (char_length(btrim(customer)) between 1 and 100),
    phone text not null check (char_length(phone) <= 40),
    pickup text not null check (char_length(btrim(pickup)) between 1 and 300),
    destination text not null check (char_length(destination) <= 300),
    pickup_at timestamptz not null check (isfinite(pickup_at)),
    drive_minutes integer not null check (drive_minutes between 1 and 1440),
    created_at timestamptz not null default clock_timestamp(),
    delivered_at timestamptz
);
alter table public.dispatch_bookings add column if not exists arrive_by timestamptz
    constraint dispatch_booking_arrival_check check (
        arrive_by is null or (isfinite(arrive_by) and arrive_by > pickup_at and btrim(destination) <> '')
    );
create index if not exists dispatch_bookings_driver_idx on public.dispatch_bookings(driver_id, created_at, id);
alter table public.dispatch_bookings enable row level security;
revoke all on public.dispatch_bookings from public, anon, authenticated;
grant select on public.dispatch_bookings to authenticated;
drop policy if exists dispatch_read_own_bookings on public.dispatch_bookings;
create policy dispatch_read_own_bookings on public.dispatch_bookings for select to authenticated using (
    exists (select 1 from public.dispatch_drivers d where d.id = driver_id)
);

create or replace function public.send_dispatch_booking(
    p_id uuid, p_driver_id uuid, p_customer text, p_phone text, p_pickup text,
    p_destination text, p_pickup_at timestamptz, p_drive_minutes integer, p_arrive_by timestamptz
) returns void language plpgsql security definer set search_path = '' as $$
begin
    if not exists (select 1 from public.dispatch_drivers d where d.id = p_driver_id and d.owner_id = auth.uid()) then
        raise exception 'Choose a driver from your fleet.' using errcode = '42501';
    end if;
    insert into public.dispatch_bookings(id, driver_id, customer, phone, pickup, destination, pickup_at, drive_minutes, arrive_by)
    values (p_id, p_driver_id, btrim(p_customer), btrim(p_phone), btrim(p_pickup), btrim(p_destination), p_pickup_at, p_drive_minutes, p_arrive_by)
    on conflict (id) do nothing;
    if not found and not exists (select 1 from public.dispatch_bookings b where b.id = p_id and b.driver_id = p_driver_id
        and b.customer = btrim(p_customer) and b.phone = btrim(p_phone) and b.pickup = btrim(p_pickup)
        and b.destination = btrim(p_destination) and b.pickup_at = p_pickup_at and b.drive_minutes = p_drive_minutes
        and b.arrive_by is not distinct from p_arrive_by) then
        raise exception 'A different booking already uses this ID.' using errcode = '23505';
    end if;
end;
$$;

create or replace function public.send_dispatch_booking(
    p_id uuid, p_driver_id uuid, p_customer text, p_phone text, p_pickup text,
    p_destination text, p_pickup_at timestamptz, p_drive_minutes integer
) returns void language sql set search_path = '' as $$
    select public.send_dispatch_booking(p_id, p_driver_id, p_customer, p_phone, p_pickup,
        p_destination, p_pickup_at, p_drive_minutes, null::timestamptz);
$$;

create or replace function public.pending_dispatch_bookings(p_token text)
returns setof public.dispatch_bookings language sql security definer set search_path = '' as $$
    select b.* from public.dispatch_bookings b join public.dispatch_drivers d on d.id = b.driver_id
    where p_token ~ '^[0-9a-f]{64}$' and d.token_hash = extensions.digest(p_token, 'sha256') and b.delivered_at is null
    order by b.created_at, b.id limit 25;
$$;

create or replace function public.ack_dispatch_bookings(p_token text, p_ids uuid[])
returns void language sql security definer set search_path = '' as $$
    update public.dispatch_bookings b set delivered_at = now() from public.dispatch_drivers d
    where b.driver_id = d.id and p_token ~ '^[0-9a-f]{64}$' and d.token_hash = extensions.digest(p_token, 'sha256')
        and b.id = any(p_ids) and b.delivered_at is null;
$$;

create or replace function public.dispatch_booking_inbox(p_token text)
returns setof public.dispatch_bookings language plpgsql stable security definer set search_path = '' as $$
begin
    if p_token is null or p_token !~ '^[0-9a-f]{64}$' or not exists (
        select 1 from public.dispatch_drivers d where d.token_hash = extensions.digest(p_token, 'sha256')
    ) then
        raise exception 'Driver pairing is invalid or revoked.' using errcode = '42501';
    end if;
    return query select * from public.pending_dispatch_bookings(p_token);
end;
$$;

revoke all on function public.send_dispatch_booking(uuid,uuid,text,text,text,text,timestamptz,integer) from public, anon, authenticated;
revoke all on function public.send_dispatch_booking(uuid,uuid,text,text,text,text,timestamptz,integer,timestamptz) from public, anon, authenticated;
revoke all on function public.pending_dispatch_bookings(text) from public, anon, authenticated;
revoke all on function public.ack_dispatch_bookings(text,uuid[]) from public, anon, authenticated;
revoke all on function public.dispatch_booking_inbox(text) from public, anon, authenticated;
grant execute on function public.send_dispatch_booking(uuid,uuid,text,text,text,text,timestamptz,integer) to authenticated;
grant execute on function public.send_dispatch_booking(uuid,uuid,text,text,text,text,timestamptz,integer,timestamptz) to authenticated;
grant execute on function public.pending_dispatch_bookings(text), public.ack_dispatch_bookings(text,uuid[]) to anon, authenticated;
grant execute on function public.dispatch_booking_inbox(text) to anon, authenticated;
