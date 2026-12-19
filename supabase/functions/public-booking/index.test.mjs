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
  if(url.endsWith("/dispatch_public_companies")) return Response.json([{link:"company-link",name:"Example Company",extra:"not public"}]);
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


// CORS preflight and companies request require no customer JWT.
vars.set("SUPABASE_PUBLISHABLE_KEYS",JSON.stringify({default:"sb_publishable_fake_default"}));
const start=calls.length;
const endpoint="https://example.supabase.co/functions/v1/public-booking";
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
