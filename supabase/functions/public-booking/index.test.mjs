// No live Supabase or Turnstile credentials or network calls are used.
import assert from "node:assert/strict";

const vars=new Map([
  ["PUBLIC_BOOKING_ORIGIN","https://bookings.example.test"],
  ["TURNSTILE_SECRET_KEY","fake-turnstile-secret"],
  ["SUPABASE_URL","https://example.supabase.co"],
  ["SUPABASE_SECRET_KEYS", JSON.stringify({default:"sb_secret_fake_default",other:"sb_secret_fake_other"})],
]);
let handler;
const calls=[];
globalThis.Deno={env:{get:name=>vars.get(name)},serve:fn=>{handler=fn;}};
globalThis.fetch=async(url,init)=>{
  calls.push({url,init});
  if(url.includes("/siteverify")){
    return Response.json({success:true,hostname:"bookings.example.test",action:"ride_booking"});
  }
  return Response.json("mock-booking-id");
};
await import("./index.ts");
const booking={link:"11111111-1111-4111-8111-111111111111",submission:"22222222-2222-4222-8222-222222222222",customer:"Rider",phone:"+12025550101",pickup:"Pickup",destination:"Destination",notes:"",passengers:1,call_consent:false,pickup_at:null,arrive_by:null,captcha:"test-token"};
function request(origin="https://bookings.example.test"){
  return new Request("https://example.supabase.co/functions/v1/public-booking",{method:"POST",headers:{origin,"Content-Type":"application/json"},body:JSON.stringify(booking)});
}
assert.equal((await handler(request("https://unauthorized.example.test"))).status,403);
assert.equal(calls.length,0);
assert.equal((await handler(request())).status,201);
assert.equal(calls.length,2);
let headers=new Headers(calls[1].init.headers);
assert.equal(headers.get("apikey"),"sb_secret_fake_default");
assert.equal(headers.has("Authorization"),false);
vars.set("PUBLIC_BOOKING_SECRET_KEY_NAME","other");
assert.equal((await handler(request())).status,201);
headers=new Headers(calls[3].init.headers);
assert.equal(headers.get("apikey"),"sb_secret_fake_other");
assert.equal(headers.has("Authorization"),false);
vars.set("PUBLIC_BOOKING_SECRET_KEY_NAME","nonexistent");
assert.equal((await handler(request())).status,503);
assert.equal(calls.length,4);
vars.set("SUPABASE_SECRET_KEYS","not JSON");
assert.equal((await handler(request())).status,503);
assert.equal(calls.length,4);
console.log("PASS: default and named secret keys, apikey-only auth, unknown and malformed configuration fail closed, origin check.");
