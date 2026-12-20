// No real Supabase credentials or network calls are used.
import assert from "node:assert/strict";
const vars=new Map([
  ["PUBLIC_BOOKING_ORIGIN","https://bookings.example.test"],
  ["SUPABASE_URL","https://example.supabase.co"],
  ["SUPABASE_SECRET_KEYS",JSON.stringify({default:"sb_secret_fake_default",other:"sb_secret_fake_other"})],
]);
let handler,rateLimited=false;
const calls=[];
globalThis.Deno={env:{get:name=>vars.get(name)},serve:fn=>{handler=fn;}};
globalThis.fetch=async(url,init)=>{
  calls.push({url,init});
  if(url.endsWith("/dispatch_public_companies")) return Response.json([{link:"company-link",name:"Example Company",extra:"not public"}]);
  assert.ok(url.endsWith("/submit_public_dispatch_booking"),"Only the intended Supabase RPC may receive a request");
  if(rateLimited)return Response.json({code:"P0001",message:"Too many recent requests"},{status:400});
  return Response.json("mock-booking-id");
};
await import("./index.ts");
const booking={link:"11111111-1111-4111-8111-111111111111",submission:"22222222-2222-4222-8222-222222222222",customer:"Rider",phone:"+12025550101",pickup:"Pickup",destination:"Destination",notes:"Please call on arrival",passengers:1,call_consent:false,pickup_at:null,arrive_by:null,round_trip:false,website:""};
const endpoint="https://example.supabase.co/functions/v1/public-booking";
const request=(body=booking,origin="https://bookings.example.test")=>new Request(endpoint,{method:"POST",headers:{origin,"Content-Type":"application/json"},body:JSON.stringify(body)});
const payload=()=>JSON.parse(calls.at(-1).init.body);
assert.equal((await handler(request(booking,"https://unauthorized.example.test"))).status,403);
assert.equal(calls.length,0);
assert.equal((await handler(request())).status,201);
assert.equal(calls.length,1);
let headers=new Headers(calls.at(-1).init.headers);
assert.equal(headers.get("apikey"),"sb_secret_fake_default");
assert.equal(headers.has("Authorization"),false);
assert.equal(payload().p_notes,booking.notes);
assert.equal(payload().p_call_consent,false);
for (const phone of ["2025550101","(202) 555-0101","1-202-555-0101","+1 (202) 555-0101"]) {
  assert.equal((await handler(request({...booking,phone}))).status,201);
  assert.equal(payload().p_phone,"+12025550101");
}
const newBooking={...booking,phone:"7195550123",pickup:"ignored legacy",destination:"ignored legacy",
  pickup_address:{street:"123 Main St",city:"Pueblo",state:"CO",zip:"81003"},
  destination_address:{street:"456 Oak St",city:"Colorado Springs",state:"co",zip:"80903-1234"},
  passenger_counts:{adults:2,children:1,elderly:1},passengers:4,round_trip:true};
assert.equal((await handler(request(newBooking))).status,201);
assert.equal(payload().p_phone,"+17195550123");
assert.equal(payload().p_pickup,"123 Main St, Pueblo, CO 81003");
assert.equal(payload().p_destination,"456 Oak St, Colorado Springs, CO 80903-1234");
assert.equal(payload().p_passengers,4);
assert.equal(payload().p_notes,"Round trip requested: return to original pickup address. Passenger breakdown: Adults 2, Children 1, Elderly 1. "+booking.notes);
const derived={...newBooking};
delete derived.passengers;
assert.equal((await handler(request(derived))).status,201);
assert.equal(payload().p_passengers,4);
const beforeDetailsInvalid=calls.length;
for (const invalid of [
  {...newBooking,phone:"719555"},
  {...newBooking,pickup_address:{...newBooking.pickup_address,zip:"123"}},
  {...newBooking,pickup_address:{...newBooking.pickup_address,state:"ZZ"}},
  {...newBooking,pickup_address:{...newBooking.pickup_address,city:" "}},
  {...newBooking,destination_address:null},
  {...newBooking,passenger_counts:{adults:0,children:0,elderly:0},passengers:0},
  {...newBooking,passenger_counts:{adults:8,children:1,elderly:0},passengers:9},
  {...newBooking,passenger_counts:{adults:1.5,children:1,elderly:0}},
  {...newBooking,passenger_counts:{adults:2,children:1,elderly:1},passengers:3},
  {...newBooking,notes:"a".repeat(490)},
]) assert.equal((await handler(request(invalid))).status,400);
assert.equal(calls.length,beforeDetailsInvalid);
console.log("PASS: US phone normalization, complete structured addresses, derived age breakdown, passenger bounds and note limits.");
assert.equal((await handler(request({...booking,round_trip:true}))).status,201);
assert.equal(payload().p_notes,"Round trip requested: return to original pickup address. "+booking.notes);
assert.equal(payload().p_destination,"Destination");
assert.equal(payload().p_call_consent,false);
assert.equal((await handler(request({...booking,round_trip:true,notes:""}))).status,201);
assert.equal(payload().p_notes,"Round trip requested: return to original pickup address.");
const beforeInvalid=calls.length;
assert.equal((await handler(request({...booking,website:"spam"}))).status,400);
assert.equal((await handler(request({...booking,round_trip:"true"}))).status,400);
assert.equal((await handler(request({...booking,round_trip:true,notes:"a".repeat(500)}))).status,400);
assert.equal((await handler(request({...booking,phone:"invalid"}))).status,400);
assert.equal(calls.length,beforeInvalid);
rateLimited=true;
assert.equal((await handler(request())).status,429);
rateLimited=false;
vars.set("PUBLIC_BOOKING_SECRET_KEY_NAME","other");
assert.equal((await handler(request())).status,201);
headers=new Headers(calls.at(-1).init.headers);
assert.equal(headers.get("apikey"),"sb_secret_fake_other");
assert.equal(headers.has("Authorization"),false);
const beforeBadKey=calls.length;
vars.set("PUBLIC_BOOKING_SECRET_KEY_NAME","nonexistent");
assert.equal((await handler(request())).status,503);
vars.set("SUPABASE_SECRET_KEYS","not JSON");
assert.equal((await handler(request())).status,503);
assert.equal(calls.length,beforeBadKey);
console.log("PASS: no CAPTCHA, one-way/round-trip notes, honeypot, field validation, rate-limit response, origin and key checks.");

vars.set("SUPABASE_PUBLISHABLE_KEYS",JSON.stringify({default:"sb_publishable_fake_default"}));
const start=calls.length;
const getRequest=new Request(endpoint+"/companies",{headers:{origin:"https://bookings.example.test"}});
const preflight=await handler(new Request(endpoint,{method:"OPTIONS",headers:{origin:"https://bookings.example.test","Access-Control-Request-Method":"POST","Access-Control-Request-Headers":"apikey,content-type"}}));
assert.equal(preflight.status,204);
assert.equal(await preflight.text(),"");
assert.equal(preflight.headers.get("access-control-allow-origin"),"https://bookings.example.test");
assert.match(preflight.headers.get("access-control-allow-methods"),/GET/);
assert.equal(calls.length,start);
const companiesResponse=await handler(getRequest);
assert.equal(companiesResponse.status,200);
assert.deepEqual(await companiesResponse.json(),[{link:"company-link",name:"Example Company"}]);
assert.equal(calls.length,start+1);
assert.equal(new Headers(calls.at(-1).init.headers).get("apikey"),"sb_publishable_fake_default");
assert.equal(new Headers(calls.at(-1).init.headers).has("authorization"),false);
assert.equal((await handler(new Request(endpoint+"/companies",{method:"POST",headers:{origin:"https://bookings.example.test"}}))).status,405);
assert.equal((await handler(new Request(endpoint+"/unknown",{headers:{origin:"https://bookings.example.test"}}))).status,404);
vars.delete("SUPABASE_PUBLISHABLE_KEYS");
assert.equal((await handler(getRequest)).status,503);
assert.equal(calls.length,start+1);
console.log("PASS: bodyless 204 preflight, GET companies with publishable key, sanitized result, method/route checks and missing configuration.");
