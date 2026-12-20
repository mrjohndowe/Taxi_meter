-- Apply after dispatch.sql, dispatch-ai.sql and dispatch-public-intake.sql.
begin;
alter table public.dispatch_ride_requests add column if not exists call_consent boolean not null default false;
alter table public.dispatch_ride_requests add column if not exists verification_due_at timestamptz;
alter table public.dispatch_ride_requests add column if not exists verification_status text not null default 'manual'
  check (verification_status in ('manual','waiting','claimed','confirmed','no_answer','declined'));
alter table public.dispatch_ride_requests add column if not exists verification_claim uuid;
alter table public.dispatch_ride_requests add column if not exists verification_claimed_at timestamptz;
alter table public.dispatch_ride_requests add column if not exists passengers integer not null default 1 check (passengers between 1 and 8);
alter table public.dispatch_ride_requests add column if not exists notes text not null default '' check (char_length(notes)<=500);
alter table public.dispatch_ride_requests add column if not exists arrive_by timestamptz;
alter table public.dispatch_ride_requests add column if not exists pickup_lat double precision check (pickup_lat between -90 and 90);
alter table public.dispatch_ride_requests add column if not exists pickup_lon double precision check (pickup_lon between -180 and 180);
alter table public.dispatch_companies add column if not exists verification_hash bytea;
create or replace function public.dispatch_public_companies()
returns table(link uuid,name text) language sql stable security definer set search_path='' as $$
 select public_booking_link,name from public.dispatch_companies where public_booking_link is not null order by name;
$$;
revoke all on function public.dispatch_public_companies() from public,anon,authenticated;
grant execute on function public.dispatch_public_companies() to anon,authenticated;

-- Only the privileged Edge Function may invoke this RPC; rate limits and idempotency are enforced below.
create or replace function public.submit_public_dispatch_booking(
 p_link uuid,p_submission uuid,p_customer text,p_phone text,p_pickup text,p_destination text,
 p_pickup_at timestamptz,p_arrive_by timestamptz,p_passengers integer,p_notes text,p_call_consent boolean
) returns uuid language plpgsql security definer set search_path='' as $$
declare company uuid; receipt uuid;
begin
 select owner_id into company from public.dispatch_companies where public_booking_link=p_link for update;
 if not found then raise exception 'Booking link unavailable' using errcode='22023'; end if;
 select id into receipt from public.dispatch_ride_requests where owner_id=company and submission_id=p_submission;
 if found then return receipt; end if;
 if p_pickup_at is not null and (not isfinite(p_pickup_at) or p_pickup_at<=now()) then
   raise exception 'Pickup must be in the future' using errcode='22023';
 end if;
 if p_arrive_by is not null and (not isfinite(p_arrive_by) or p_arrive_by<=coalesce(p_pickup_at,now())) then
   raise exception 'Arrival must be after pickup' using errcode='22023';
 end if;
 if (select count(*) from public.dispatch_ride_requests where owner_id=company and phone=p_phone and created_at>now()-interval '30 minutes')>=3
 or (select count(*) from public.dispatch_ride_requests where owner_id=company and created_at>now()-interval '1 minute')>=15 then
   raise exception 'Too many recent requests' using errcode='P0001';
 end if;
 insert into public.dispatch_ride_requests(owner_id,submission_id,customer,phone,pickup,destination,pickup_at,arrive_by,passengers,notes,call_consent,verification_status,verification_due_at)
 values(company,p_submission,btrim(p_customer),btrim(p_phone),btrim(p_pickup),btrim(p_destination),p_pickup_at,p_arrive_by,p_passengers,btrim(p_notes),coalesce(p_call_consent,false),
 case when p_call_consent then 'waiting' else 'manual' end,case when p_call_consent then now()+interval '5 minutes' else null end)
 returning id into receipt;
 return receipt;
end $$;
revoke all on function public.submit_public_dispatch_booking(uuid,uuid,text,text,text,text,timestamptz,timestamptz,integer,text,boolean) from public,anon,authenticated;
grant execute on function public.submit_public_dispatch_booking(uuid,uuid,text,text,text,text,timestamptz,timestamptz,integer,text,boolean) to service_role;

-- Dedicated verification credentials cannot modify or delete bookings.
create or replace function public.rotate_dispatch_verifier(p_enabled boolean)
returns text language plpgsql security definer set search_path='' as $$
declare token text;
begin
 if p_enabled then token:=encode(extensions.gen_random_bytes(32),'hex'); end if;
 update public.dispatch_companies set verification_hash=extensions.digest(token,'sha256') where owner_id=auth.uid();
 if not found then raise exception 'Dispatcher required' using errcode='42501'; end if;
 return token;
end $$;
create or replace function public.claim_dispatch_confirmation(p_key text)
returns jsonb language plpgsql security definer set search_path='' as $$
declare company uuid; ride public.dispatch_ride_requests%rowtype;
begin
 select owner_id into company from public.dispatch_companies where verification_hash=extensions.digest(p_key,'sha256') for share;
 if not found then raise exception 'Invalid verifier key' using errcode='42501'; end if;
 select * into ride from public.dispatch_ride_requests where owner_id=company and state='pending' and call_consent
 and verification_status='waiting' and verification_due_at<=now()
 and (pickup_at is null or pickup_at>now()) order by verification_due_at for update skip locked limit 1;
 if not found then return null; end if;
 update public.dispatch_ride_requests set verification_status='claimed',verification_claim=gen_random_uuid(),verification_claimed_at=now()
 where id=ride.id returning * into ride;
 return jsonb_build_object('id',ride.id,'claim',ride.verification_claim,'customer',ride.customer,'phone',ride.phone,'pickup',ride.pickup,'destination',ride.destination,'pickup_at',ride.pickup_at,'arrive_by',ride.arrive_by,'passengers',ride.passengers,'notes',ride.notes);
end $$;

-- Assign by approximate straight-line distance with a conservative 20 mph
-- estimate and 10-minute buffer. Only fresh, available drivers with no
-- overlapping jobs are eligible; never claim that this is a road-route ETA.
create or replace function public.auto_assign_dispatch_request(p_id uuid,p_lat double precision,p_lon double precision,p_trip_minutes integer)
returns uuid language plpgsql security definer set search_path='' as $$
declare ride public.dispatch_ride_requests%rowtype; selected uuid; deadhead integer; start_at timestamptz;
begin
 select * into ride from public.dispatch_ride_requests where id=p_id and state='pending' and verification_status='confirmed' for update;
 if not found then return null; end if;
 if p_lat is null or p_lon is null or not (p_lat between -90 and 90 and p_lon between -180 and 180) or p_trip_minutes is null or p_trip_minutes not between 1 and 1440 then return null; end if;
 update public.dispatch_ride_requests set pickup_lat=p_lat,pickup_lon=p_lon where id=p_id;
 perform 1 from public.dispatch_companies where owner_id=ride.owner_id for update;
 start_at:=coalesce(ride.pickup_at,now());
 if ride.pickup_at is not null and start_at<=now() then return null; end if;
 select d.id, x.minutes into selected,deadhead from public.dispatch_drivers d
 cross join lateral (select greatest(1,ceil(2*3959*asin(sqrt(least(1.0,greatest(0.0,
   sin(radians(d.latitude-p_lat)/2)^2+cos(radians(p_lat))*cos(radians(d.latitude))*sin(radians(d.longitude-p_lon)/2)^2))))*3)::integer) minutes) x
 where d.owner_id=ride.owner_id and d.token_hash is not null and d.status='available'
 and d.updated_at>now()-interval '90 seconds' and d.latitude is not null and d.longitude is not null
 and (ride.pickup_at is null or now()+make_interval(mins=>x.minutes+10)<=start_at)
 and not exists(select 1 from public.dispatch_bookings b where b.driver_id=d.id
 and b.pickup_at-make_interval(mins=>b.drive_minutes+10)<coalesce(ride.pickup_at,now()+make_interval(mins=>x.minutes+10))+make_interval(mins=>p_trip_minutes+10)
 and coalesce(b.arrive_by,b.pickup_at+interval '2 hours')>start_at-make_interval(mins=>x.minutes+10))
 and (ride.arrive_by is null or coalesce(ride.pickup_at,now()+make_interval(mins=>x.minutes+10))+make_interval(mins=>p_trip_minutes)<=ride.arrive_by)
 order by x.minutes,d.updated_at desc,d.id limit 1 for update of d;
 if selected is null then return null; end if;
 if ride.pickup_at is null then start_at:=now()+make_interval(mins=>deadhead+10); end if;
 if ride.arrive_by is not null and start_at+make_interval(mins=>p_trip_minutes)>ride.arrive_by then return null; end if;
 insert into public.dispatch_bookings(id,driver_id,customer,phone,pickup,destination,pickup_at,drive_minutes,arrive_by)
 values(ride.id,selected,ride.customer,ride.phone,ride.pickup,ride.destination,start_at,deadhead,ride.arrive_by);
 update public.dispatch_ride_requests set state='dispatched',revision=revision+1 where id=p_id;
 return selected;
end $$;
create or replace function public.finish_dispatch_confirmation(p_key text,p_id uuid,p_claim uuid,p_result text,p_lat double precision default null,p_lon double precision default null,p_trip_minutes integer default null)
returns uuid language plpgsql security definer set search_path='' as $$
declare company uuid;
begin
 if p_result is null or p_result not in ('confirmed','no_answer','declined') then raise exception 'Invalid result' using errcode='22023'; end if;
 select owner_id into company from public.dispatch_companies where verification_hash=extensions.digest(p_key,'sha256') for update;
 if not found then raise exception 'Invalid verifier key' using errcode='42501'; end if;
 update public.dispatch_ride_requests set verification_status=p_result,verification_claim=null,
 state=case when p_result='declined' then 'cancelled' else state end,revision=revision+1
 where id=p_id and owner_id=company and verification_claim=p_claim and verification_status='claimed' and state='pending';
 if not found then raise exception 'Confirmation no longer current' using errcode='P0001'; end if;
 if p_result='confirmed' then return public.auto_assign_dispatch_request(p_id,p_lat,p_lon,p_trip_minutes); end if;
 return null;
end $$;
create or replace function public.review_and_auto_assign(p_id uuid,p_revision integer,p_lat double precision,p_lon double precision,p_trip_minutes integer)
returns uuid language plpgsql security definer set search_path='' as $$
begin
 perform 1 from public.dispatch_companies where owner_id=auth.uid() for update;
 update public.dispatch_ride_requests set verification_status='confirmed',verification_claim=null,revision=revision+1
 where id=p_id and owner_id=auth.uid() and revision=p_revision and state='pending';
 if not found then raise exception 'Request changed; refresh queue' using errcode='P0001'; end if;
 return public.auto_assign_dispatch_request(p_id,p_lat,p_lon,p_trip_minutes);
end $$;
revoke all on function public.auto_assign_dispatch_request(uuid,double precision,double precision,integer) from public,anon,authenticated;
revoke all on function public.rotate_dispatch_verifier(boolean),public.review_and_auto_assign(uuid,integer,double precision,double precision,integer) from public,anon,authenticated;
grant execute on function public.rotate_dispatch_verifier(boolean),public.review_and_auto_assign(uuid,integer,double precision,double precision,integer) to authenticated;
revoke all on function public.claim_dispatch_confirmation(text),public.finish_dispatch_confirmation(text,uuid,uuid,text,double precision,double precision,integer) from public,anon,authenticated;
grant execute on function public.claim_dispatch_confirmation(text),public.finish_dispatch_confirmation(text,uuid,uuid,text,double precision,double precision,integer) to anon,authenticated;

-- Invalidate a claimed/confirmed verification when contact or ride data changes.
create or replace function public.edit_dispatch_ride_request(
 p_id uuid,p_revision integer,p_customer text,p_phone text,p_pickup text,p_destination text,p_pickup_at timestamptz
) returns integer language plpgsql security definer set search_path='' as $$
declare next_revision integer;
begin
 if p_pickup_at is not null and (not isfinite(p_pickup_at) or p_pickup_at<=now()) then raise exception 'Choose a future pickup' using errcode='22023'; end if;
 update public.dispatch_ride_requests set customer=btrim(p_customer),
 call_consent=call_consent and phone=btrim(p_phone),
 verification_status=case when call_consent and phone=btrim(p_phone) then 'waiting' else 'manual' end,
 verification_due_at=case when call_consent and phone=btrim(p_phone) then now()+interval '5 minutes' else null end,
 verification_claim=null,verification_claimed_at=null,phone=btrim(p_phone),pickup=btrim(p_pickup),
 destination=btrim(p_destination),pickup_at=p_pickup_at,revision=revision+1
 where id=p_id and owner_id=auth.uid() and revision=p_revision and state='pending'
 and (arrive_by is null or arrive_by>coalesce(p_pickup_at,now()))
 returning revision into next_revision;
 if not found then raise exception 'Request unavailable, invalid arrival deadline, or changed; refresh the queue' using errcode='P0001'; end if;
 return next_revision;
end $$;

commit;

