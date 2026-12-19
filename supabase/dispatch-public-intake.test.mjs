// Run in an isolated embedded Postgres instance; never uses production secrets.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import { resolve } from 'node:path';
const pkg = resolve(process.argv[2] || 'node_modules/@electric-sql/pglite', 'dist');
const { PGlite } = await import(pathToFileURL(resolve(pkg, 'index.js')));
const { pgcrypto } = await import(pathToFileURL(resolve(pkg, 'contrib/pgcrypto.js')));
const db = new PGlite({ extensions: { pgcrypto } });
const a = '11111111-1111-4111-8111-111111111111';
const b = '22222222-2222-4222-8222-222222222222';
const da = '33333333-3333-4333-8333-333333333333';
const dbId = '44444444-4444-4444-8444-444444444444';
const submission = '55555555-5555-4555-8555-555555555555';
const otherSubmission = '66666666-6666-4666-8666-666666666666';
const token = 'a'.repeat(64);
const otherToken = 'b'.repeat(64);
const q = async (sql, params=[]) => (await db.query(sql, params)).rows;
const role = async (r, who='') => {
  await db.exec('reset role');
  await q("select set_config('request.jwt.claim.sub',$1,false)", [who]);
  await db.exec('set role ' + r);
};
try {
  await db.exec(`create role anon; create role authenticated; create role service_role;
    create schema auth; create table auth.users(id uuid primary key);
    create function auth.uid() returns uuid language sql stable as
    $$ select nullif(current_setting('request.jwt.claim.sub',true),'')::uuid $$;
    grant usage on schema auth to anon, authenticated, service_role;`);
  for (const f of ['dispatch.sql','dispatch-public-intake.sql']) {
    await db.exec(await readFile(new URL(f, import.meta.url), 'utf8'));
  }
  await q('insert into auth.users values ($1),($2)',[a,b]);
  await q("insert into public.dispatch_companies(owner_id,name) values ($1,'Company A'),($2,'Company B')",[a,b]);
  await q("insert into public.dispatch_drivers(id,owner_id,name,token_hash) values ($1,$2,'Driver A',extensions.digest($3::text,'sha256')),($4,$5,'Driver B',extensions.digest($6::text,'sha256'))",[da,a,token,dbId,b,otherToken]);
  await role('authenticated',a);
  const [{link}] = await q('select public.set_dispatch_public_booking(true) link');
  const submit = 'select public.submit_dispatch_ride_request($1,$2,$3,$4,$5,$6,null) receipt';
  const inputs = [link,submission,'Fake Rider','+12025550101','Test pickup','Test destination'];
  await role('anon');
  await assert.rejects(q(submit, inputs), {code:'42501'});
  await assert.rejects(q('select * from public.dispatch_ride_requests'), {code:'42501'});
  await role('service_role');
  const [{receipt}] = await q(submit, inputs);
  assert.deepEqual(await q(submit, inputs), [{receipt}]);
  const [{receipt: cancelled}] = await q(submit,[link,otherSubmission,...inputs.slice(2)]);
  await role('authenticated',b);
  assert.deepEqual(await q('select id from public.dispatch_ride_requests'), []);
  await assert.rejects(q('select public.cancel_dispatch_ride_request($1,1)',[receipt]),{code:'P0001'});
  await role('authenticated',a);
  assert.equal((await q('select id from public.dispatch_ride_requests')).length, 2);
  await q('select public.cancel_dispatch_ride_request($1,1)',[cancelled]);
  await assert.rejects(q('select public.dispatch_reviewed_ride_request($1,2,$2,8)',[cancelled,da]),{code:'P0001'});
  assert.deepEqual(await q("select public.edit_dispatch_ride_request($1,1,'Fake Rider','+12025550101','Changed pickup','Test destination',null) rev",[receipt]),[{rev:2}]);
  await assert.rejects(q('select public.dispatch_reviewed_ride_request($1,1,$2,8)',[receipt,da]),{code:'P0001'});
  await assert.rejects(q('select public.dispatch_reviewed_ride_request($1,2,$2,8)',[receipt,dbId]),{code:'42501'});
  assert.deepEqual(await q('select public.dispatch_reviewed_ride_request($1,2,$2,8) id',[receipt,da]),[{id:receipt}]);
  await assert.rejects(q('select public.dispatch_reviewed_ride_request($1,2,$2,8)',[receipt,da]),{code:'P0001'});
  await q('select public.set_dispatch_public_booking(false)');
  await role('service_role');
  await assert.rejects(q(submit,inputs),{code:'22023'});
  await role('anon');
  assert.deepEqual(await q('select id,pickup from public.dispatch_booking_inbox($1)',[otherToken]),[]);
  assert.deepEqual(await q('select id,pickup from public.dispatch_booking_inbox($1)',[token]),[{id:receipt,pickup:'Changed pickup'}]);
  await q('select public.ack_dispatch_bookings($1,$2::uuid[])',[token,[receipt]]);
  assert.deepEqual(await q('select id from public.dispatch_booking_inbox($1)',[token]),[]);
  console.log('PASS: guest gateway boundary, idempotency, separate company queues, edits and stale revisions, cancellation, driver inbox and acknowledgment.');
} finally { await db.close(); }
