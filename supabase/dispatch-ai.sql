
-- Company-scoped AI credentials. Only hashes are stored.
create table if not exists public.dispatch_ai_keys (
 id uuid primary key default gen_random_uuid(),
 owner_id uuid not null references public.dispatch_companies(owner_id) on delete cascade,
 label text not null,
 token_hash bytea not null unique,
 created_at timestamptz not null default now(),
 revoked_at timestamptz
);
alter table public.dispatch_ai_keys enable row level security;
revoke all on public.dispatch_ai_keys from public, anon, authenticated;

create or replace function public.create_dispatch_ai_key(p_label text)
returns text language plpgsql security definer set search_path = '' as $$
declare token text := encode(extensions.gen_random_bytes(32),'hex');
begin
 if not exists(select 1 from public.dispatch_companies where owner_id=auth.uid()) then
 raise exception 'Dispatcher required' using errcode='42501'; end if;
 insert into public.dispatch_ai_keys(owner_id,label,token_hash)
 values(auth.uid(),left(btrim(p_label),100),extensions.digest(token,'sha256'));
 return token;
end $$;

create or replace function public.list_dispatch_ai_keys()
returns table(id uuid,label text,created_at timestamptz,revoked_at timestamptz)
language sql security definer set search_path = '' as $$
 select k.id,k.label,k.created_at,k.revoked_at from public.dispatch_ai_keys k where k.owner_id=auth.uid();
$$;

create or replace function public.revoke_dispatch_ai_key(p_id uuid)
returns void language sql security definer set search_path = '' as $$
 update public.dispatch_ai_keys set revoked_at=now() where id=p_id and owner_id=auth.uid();
$$;

create or replace function public.dispatch_ai_drivers(p_key text)
returns table(id uuid,name text,vehicle text,status text,updated_at timestamptz)
language sql security definer set search_path = '' as $$
 select d.id,d.name,d.vehicle,d.status,d.updated_at from public.dispatch_drivers d
 join public.dispatch_ai_keys k on k.owner_id=d.owner_id
 where k.token_hash=extensions.digest(p_key,'sha256') and k.revoked_at is null and d.token_hash is not null;
$$;

create or replace function public.dispatch_ai_book(p_key text,p_id uuid,p_driver_id uuid,p_customer text,p_phone text,p_pickup text,p_destination text,p_pickup_at timestamptz,p_drive_minutes integer,p_arrive_by timestamptz default null)
returns uuid language plpgsql security definer set search_path = '' as $$
declare company uuid;
begin
 select owner_id into company from public.dispatch_ai_keys where token_hash=extensions.digest(p_key,'sha256') and revoked_at is null for share;
 if company is null then raise exception 'Invalid AI key' using errcode='42501'; end if;
 perform 1 from public.dispatch_drivers where id=p_driver_id and owner_id=company and token_hash is not null for share;
 if not found then raise exception 'Invalid company driver' using errcode='42501'; end if;
 if p_pickup_at <= now() then raise exception 'Pickup must be in the future' using errcode='22023'; end if;
 insert into public.dispatch_bookings(id,driver_id,customer,phone,pickup,destination,pickup_at,drive_minutes,arrive_by)
 values(p_id,p_driver_id,btrim(p_customer),btrim(p_phone),btrim(p_pickup),btrim(p_destination),p_pickup_at,p_drive_minutes,p_arrive_by)
 on conflict(id) do nothing;
 if not found and not exists(select 1 from public.dispatch_bookings b where b.id=p_id and b.driver_id=p_driver_id and b.customer=btrim(p_customer) and b.phone=btrim(p_phone) and b.pickup=btrim(p_pickup) and b.destination=btrim(p_destination) and b.pickup_at=p_pickup_at and b.drive_minutes=p_drive_minutes and b.arrive_by is not distinct from p_arrive_by) then
 raise exception 'Booking ID conflict' using errcode='23505'; end if;
 return p_id;
end $$;

create or replace function public.dispatch_ai_booking_status(p_key text,p_id uuid)
returns table(id uuid,driver_id uuid,pickup_at timestamptz,delivered_at timestamptz)
language sql security definer set search_path = '' as $$
 select b.id,b.driver_id,b.pickup_at,b.delivered_at from public.dispatch_bookings b
 join public.dispatch_drivers d on d.id=b.driver_id join public.dispatch_ai_keys k on k.owner_id=d.owner_id
 where b.id=p_id and k.token_hash=extensions.digest(p_key,'sha256') and k.revoked_at is null;
$$;
revoke all on function public.create_dispatch_ai_key(text),public.list_dispatch_ai_keys(),public.revoke_dispatch_ai_key(uuid),public.dispatch_ai_drivers(text),public.dispatch_ai_book(text,uuid,uuid,text,text,text,text,timestamptz,integer,timestamptz),public.dispatch_ai_booking_status(text,uuid) from public,anon,authenticated;
grant execute on function public.create_dispatch_ai_key(text),public.list_dispatch_ai_keys(),public.revoke_dispatch_ai_key(uuid) to authenticated;
grant execute on function public.dispatch_ai_drivers(text),public.dispatch_ai_book(text,uuid,uuid,text,text,text,text,timestamptz,integer,timestamptz),public.dispatch_ai_booking_status(text,uuid) to anon,authenticated;

