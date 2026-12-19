-- Apply after dispatch.sql in an isolated Supabase project first.
-- Never expose service-role credentials. The public HTTP gateway must enforce
-- abuse protection before calling submit_dispatch_ride_request.
begin;
alter table public.dispatch_companies add column if not exists public_booking_link uuid unique;
create table if not exists public.dispatch_ride_requests (
    id uuid primary key default gen_random_uuid(),
    owner_id uuid not null references public.dispatch_companies(owner_id) on delete cascade,
    submission_id uuid not null,
    customer text not null check (char_length(customer) between 1 and 100),
    phone text not null check (phone ~ '^\+[1-9][0-9]{7,14}$'),
    pickup text not null check (char_length(pickup) between 1 and 300),
    destination text not null check (char_length(destination) between 1 and 300),
    pickup_at timestamptz check (isfinite(pickup_at)),
    revision integer not null default 1,
    state text not null default 'pending' check (state in ('pending', 'cancelled', 'dispatched')),
    created_at timestamptz not null default now(),
    unique (owner_id, submission_id)
);
create index if not exists dispatch_ride_requests_queue_idx
    on public.dispatch_ride_requests(owner_id, state, created_at);
alter table public.dispatch_ride_requests enable row level security;
revoke all on public.dispatch_ride_requests from public, anon, authenticated;
grant select on public.dispatch_ride_requests to authenticated;
drop policy if exists dispatch_ride_requests_owner on public.dispatch_ride_requests;
create policy dispatch_ride_requests_owner on public.dispatch_ride_requests for select to authenticated
    using (owner_id = (select auth.uid()));

create or replace function public.set_dispatch_public_booking(p_enabled boolean)
returns uuid language plpgsql security definer set search_path = '' as $$
declare link uuid;
begin
    if p_enabled is null then raise exception 'Specify whether booking is enabled' using errcode = '22023'; end if;
    update public.dispatch_companies
    set public_booking_link = case when p_enabled then coalesce(public_booking_link, gen_random_uuid()) else null end
    where owner_id = auth.uid()
    returning public_booking_link into link;
    if not found then raise exception 'Dispatcher required' using errcode = '42501'; end if;
    return link;
end;
$$;

create or replace function public.submit_dispatch_ride_request(
    p_link uuid, p_submission uuid, p_customer text, p_phone text,
    p_pickup text, p_destination text, p_pickup_at timestamptz
) returns uuid language plpgsql security definer set search_path = '' as $$
declare company uuid; receipt uuid;
begin
    select owner_id into company from public.dispatch_companies where public_booking_link = p_link for share;
    if not found then raise exception 'Booking link not available' using errcode = '22023'; end if;
    select id into receipt from public.dispatch_ride_requests where owner_id = company and submission_id = p_submission;
    if found then return receipt; end if;
    if p_pickup_at is not null and (not isfinite(p_pickup_at) or p_pickup_at <= now()) then
        raise exception 'Scheduled pickup must be in the future' using errcode = '22023';
    end if;
    insert into public.dispatch_ride_requests(owner_id, submission_id, customer, phone, pickup, destination, pickup_at)
    values (company, p_submission, btrim(p_customer), btrim(p_phone), btrim(p_pickup), btrim(p_destination), p_pickup_at)
    on conflict (owner_id, submission_id) do nothing returning id into receipt;
    if not found then
        select id into receipt from public.dispatch_ride_requests where owner_id = company and submission_id = p_submission;
    end if;
    return receipt;
end;
$$;

create or replace function public.edit_dispatch_ride_request(
    p_id uuid, p_revision integer, p_customer text, p_phone text,
    p_pickup text, p_destination text, p_pickup_at timestamptz
) returns integer language plpgsql security definer set search_path = '' as $$
declare next_revision integer;
begin
    update public.dispatch_ride_requests
    set customer = btrim(p_customer), phone = btrim(p_phone), pickup = btrim(p_pickup),
        destination = btrim(p_destination), pickup_at = p_pickup_at, revision = revision + 1
    where id = p_id and owner_id = auth.uid() and revision = p_revision and state = 'pending'
    returning revision into next_revision;
    if not found then raise exception 'Request unavailable or changed; refresh the queue' using errcode = 'P0001'; end if;
    return next_revision;
end;
$$;

create or replace function public.cancel_dispatch_ride_request(p_id uuid, p_revision integer)
returns void language plpgsql security definer set search_path = '' as $$
begin
    update public.dispatch_ride_requests set state = 'cancelled', revision = revision + 1
    where id = p_id and owner_id = auth.uid() and revision = p_revision and state = 'pending';
    if not found then raise exception 'Request unavailable or changed; refresh the queue' using errcode = 'P0001'; end if;
end;
$$;

-- An explicit dispatcher action after manual confirmation. Creates the existing
-- Android delivery format; does not change already dispatched rides.
create or replace function public.dispatch_reviewed_ride_request(
    p_id uuid, p_revision integer, p_driver_id uuid, p_drive_minutes integer
) returns uuid language plpgsql security definer set search_path = '' as $$
declare ride public.dispatch_ride_requests%rowtype;
begin
    select * into ride from public.dispatch_ride_requests
    where id = p_id and owner_id = auth.uid() and revision = p_revision and state = 'pending' for update;
    if not found then raise exception 'Request unavailable or changed; refresh the queue' using errcode = 'P0001'; end if;
    if not exists (select 1 from public.dispatch_drivers
        where id = p_driver_id and owner_id = ride.owner_id and token_hash is not null) then
        raise exception 'Choose a paired driver from your fleet' using errcode = '42501';
    end if;
    if ride.pickup_at is not null and ride.pickup_at <= now() then
        raise exception 'Update the expired pickup time first' using errcode = '22023';
    end if;
    perform public.send_dispatch_booking(ride.id, p_driver_id, ride.customer, ride.phone, ride.pickup,
        ride.destination, coalesce(ride.pickup_at, clock_timestamp()), p_drive_minutes, null::timestamptz);
    update public.dispatch_ride_requests set state = 'dispatched', revision = revision + 1 where id = ride.id;
    return ride.id;
end;
$$;
revoke all on function public.set_dispatch_public_booking(boolean),
    public.edit_dispatch_ride_request(uuid,integer,text,text,text,text,timestamptz),
    public.cancel_dispatch_ride_request(uuid,integer), public.dispatch_reviewed_ride_request(uuid,integer,uuid,integer)
    from public, anon, authenticated;
grant execute on function public.set_dispatch_public_booking(boolean),
    public.edit_dispatch_ride_request(uuid,integer,text,text,text,text,timestamptz),
    public.cancel_dispatch_ride_request(uuid,integer), public.dispatch_reviewed_ride_request(uuid,integer,uuid,integer)
    to authenticated;
revoke all on function public.submit_dispatch_ride_request(uuid,uuid,text,text,text,text,timestamptz)
    from public, anon, authenticated;
grant execute on function public.submit_dispatch_ride_request(uuid,uuid,text,text,text,text,timestamptz) to service_role;
commit;
