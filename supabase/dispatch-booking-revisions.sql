-- Apply after the public confirmation migration. Versioned delivery messages
-- let a newer Android app replace or remove existing local bookings.
begin;
alter table public.dispatch_bookings add column if not exists revision integer not null default 1;
alter table public.dispatch_bookings add column if not exists passengers integer not null default 1 check(passengers between 1 and 8);
alter table public.dispatch_bookings add column if not exists notes text not null default '' check(char_length(notes)<=500);
create table if not exists public.dispatch_booking_events (
 seq bigint generated always as identity unique,
 id uuid primary key default gen_random_uuid(),
 booking_id uuid not null,
 driver_id uuid not null references public.dispatch_drivers(id) on delete cascade,
 operation text not null check(operation in ('upsert','remove')),
 payload jsonb,
 acknowledged_at timestamptz,
 created_at timestamptz not null default now()
);
create index if not exists dispatch_events_inbox_idx on public.dispatch_booking_events(driver_id,seq) where acknowledged_at is null;
alter table public.dispatch_booking_events enable row level security;
revoke all on public.dispatch_booking_events from public,anon,authenticated;
create or replace function public.dispatch_booking_revision()
returns trigger language plpgsql security definer set search_path='' as $$
begin
 new.revision:=old.revision+1;
 new.delivered_at:=null;
 return new;
end $$;
drop trigger if exists booking_revision on public.dispatch_bookings;
create trigger booking_revision before update of driver_id,customer,phone,pickup,destination,pickup_at,drive_minutes,arrive_by,passengers,notes
 on public.dispatch_bookings for each row execute function public.dispatch_booking_revision();

create or replace function public.dispatch_booking_event()
returns trigger language plpgsql security definer set search_path='' as $$
begin
 if tg_op='DELETE' then
   -- On a cascading driver deletion the parent may already be gone.
   if exists(select 1 from public.dispatch_drivers where id=old.driver_id) then
     insert into public.dispatch_booking_events(booking_id,driver_id,operation) values(old.id,old.driver_id,'remove');
   end if;
   return old;
 end if;
 if tg_op='UPDATE' then
   if old.driver_id<>new.driver_id then
     insert into public.dispatch_booking_events(booking_id,driver_id,operation) values(old.id,old.driver_id,'remove');
   end if;
 end if;
 insert into public.dispatch_booking_events(booking_id,driver_id,operation,payload)
 values(new.id,new.driver_id,'upsert',to_jsonb(new));
 return new;
end $$;
drop trigger if exists booking_event on public.dispatch_bookings;
create trigger booking_event after insert or update of driver_id,customer,phone,pickup,destination,pickup_at,drive_minutes,arrive_by,passengers,notes or delete
 on public.dispatch_bookings for each row execute function public.dispatch_booking_event();

-- Initial pending rows only. Previously delivered bookings should not be
-- reintroduced on phones upon migration.
insert into public.dispatch_booking_events(booking_id,driver_id,operation,payload)
 select b.id,b.driver_id,'upsert',to_jsonb(b) from public.dispatch_bookings b
 where b.delivered_at is null and not exists(select 1 from public.dispatch_booking_events e where e.booking_id=b.id);

create or replace function public.dispatch_booking_event_inbox(p_token text)
returns table(event_id uuid,booking_id uuid,operation text,payload jsonb)
language plpgsql security definer set search_path='' as $$
declare driver uuid;
begin
 select id into driver from public.dispatch_drivers where token_hash=extensions.digest(p_token,'sha256');
 if driver is null then raise exception 'Invalid driver key' using errcode='42501'; end if;
 return query select e.id,e.booking_id,e.operation,e.payload from public.dispatch_booking_events e
 where e.driver_id=driver and e.acknowledged_at is null order by e.seq limit 25;
end $$;

create or replace function public.ack_dispatch_booking_events(p_token text,p_ids uuid[])
returns void language plpgsql security definer set search_path='' as $$
declare driver uuid;
begin
 select id into driver from public.dispatch_drivers where token_hash=extensions.digest(p_token,'sha256');
 if driver is null then raise exception 'Invalid driver key' using errcode='42501'; end if;
 update public.dispatch_booking_events set acknowledged_at=now() where driver_id=driver and id=any(p_ids);
 update public.dispatch_bookings b set delivered_at=now()
 where b.driver_id=driver and b.delivered_at is null and exists(
 select 1 from public.dispatch_booking_events e where e.driver_id=driver and e.booking_id=b.id and e.id=any(p_ids)
 and e.operation='upsert' and (e.payload->>'revision')::integer=b.revision);
end $$;

create or replace function public.edit_dispatch_booking(p_id uuid,p_revision integer,p_driver_id uuid,p_customer text,p_phone text,p_pickup text,p_destination text,p_pickup_at timestamptz,p_drive_minutes integer,p_arrive_by timestamptz)
returns integer language plpgsql security definer set search_path='' as $$
declare company uuid:=auth.uid(); next_revision integer;
begin
 if not exists(select 1 from public.dispatch_drivers where id=p_driver_id and owner_id=company and token_hash is not null) then raise exception 'Choose a paired driver from your company' using errcode='42501'; end if;
 update public.dispatch_bookings b set driver_id=p_driver_id,customer=btrim(p_customer),phone=btrim(p_phone),pickup=btrim(p_pickup),destination=btrim(p_destination),pickup_at=p_pickup_at,drive_minutes=p_drive_minutes,arrive_by=p_arrive_by
 where b.id=p_id and b.revision=p_revision and exists(select 1 from public.dispatch_drivers d where d.id=b.driver_id and d.owner_id=company)
 returning b.revision into next_revision;
 if not found then raise exception 'Booking unavailable or changed; refresh the list' using errcode='P0001'; end if;
 return next_revision;
end $$;
-- Existing AI keys are company-scoped dispatcher credentials. They can edit
-- only bookings currently owned by that company, using optimistic concurrency.
create or replace function public.dispatch_ai_edit_booking(p_key text,p_id uuid,p_revision integer,p_driver_id uuid,p_customer text,p_phone text,p_pickup text,p_destination text,p_pickup_at timestamptz,p_drive_minutes integer,p_arrive_by timestamptz)
returns integer language plpgsql security definer set search_path='' as $$
declare company uuid; next_revision integer;
begin
 select owner_id into company from public.dispatch_ai_keys where token_hash=extensions.digest(p_key,'sha256') and revoked_at is null for share;
 if company is null or not exists(select 1 from public.dispatch_drivers where id=p_driver_id and owner_id=company and token_hash is not null) then raise exception 'Invalid company or driver' using errcode='42501'; end if;
 update public.dispatch_bookings b set driver_id=p_driver_id,customer=btrim(p_customer),phone=btrim(p_phone),pickup=btrim(p_pickup),destination=btrim(p_destination),pickup_at=p_pickup_at,drive_minutes=p_drive_minutes,arrive_by=p_arrive_by
 where b.id=p_id and b.revision=p_revision and exists(select 1 from public.dispatch_drivers d where d.id=b.driver_id and d.owner_id=company)
 returning b.revision into next_revision;
 if not found then raise exception 'Booking unavailable or changed; refresh the list' using errcode='P0001'; end if;
 return next_revision;
end $$;
create or replace function public.dispatch_ai_find_bookings(p_key text,p_query text default '')
returns setof public.dispatch_bookings language plpgsql stable security definer set search_path='' as $$
declare company uuid;
begin
 select owner_id into company from public.dispatch_ai_keys where token_hash=extensions.digest(p_key,'sha256') and revoked_at is null;
 if company is null then raise exception 'Invalid AI key' using errcode='42501'; end if;
 return query select b.* from public.dispatch_bookings b join public.dispatch_drivers d on d.id=b.driver_id
 where d.owner_id=company and (p_query='' or position(lower(p_query) in lower(b.customer))>0 or position(p_query in b.phone)>0 or b.id::text=p_query)
 order by b.pickup_at desc limit 50;
end $$;
revoke all on function public.dispatch_booking_revision(),public.dispatch_booking_event() from public,anon,authenticated;
revoke all on function public.dispatch_booking_event_inbox(text),public.ack_dispatch_booking_events(text,uuid[]),public.dispatch_ai_edit_booking(text,uuid,integer,uuid,text,text,text,text,timestamptz,integer,timestamptz),public.dispatch_ai_find_bookings(text,text) from public,anon,authenticated;
grant execute on function public.dispatch_booking_event_inbox(text),public.ack_dispatch_booking_events(text,uuid[]),public.dispatch_ai_edit_booking(text,uuid,integer,uuid,text,text,text,text,timestamptz,integer,timestamptz),public.dispatch_ai_find_bookings(text,text) to anon,authenticated;
revoke all on function public.edit_dispatch_booking(uuid,integer,uuid,text,text,text,text,timestamptz,integer,timestamptz) from public,anon,authenticated;
grant execute on function public.edit_dispatch_booking(uuid,integer,uuid,text,text,text,text,timestamptz,integer,timestamptz) to authenticated;
-- Persist public passenger count and notes into dispatched booking payload.
create or replace function public.copy_public_dispatch_details()
returns trigger language plpgsql security definer set search_path='' as $$
begin
 if new.state='dispatched' and old.state<>'dispatched' then
   update public.dispatch_bookings set passengers=new.passengers,notes=new.notes,arrive_by=coalesce(new.arrive_by,arrive_by) where id=new.id;
 end if;
 return new;
end $$;
drop trigger if exists copy_public_details on public.dispatch_ride_requests;
create trigger copy_public_details after update of state on public.dispatch_ride_requests for each row execute function public.copy_public_dispatch_details();
revoke all on function public.copy_public_dispatch_details() from public,anon,authenticated;
commit;

