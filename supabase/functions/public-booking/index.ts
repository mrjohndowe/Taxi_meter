// Deploy with verify_jwt=false: customers have no Supabase account.
// Only this server has the service role. The database RPC enforces booking rate limits and idempotency.
const origin = Deno.env.get("PUBLIC_BOOKING_ORIGIN") || "";
const cors = {"Access-Control-Allow-Origin":origin,"Access-Control-Allow-Headers":"apikey, content-type, authorization","Access-Control-Allow-Methods":"GET, POST, OPTIONS","Vary":"Origin"};
const respond = (body: unknown,status=200) => new Response(JSON.stringify(body),{status,headers:{...cors,"Content-Type":"application/json","Cache-Control":"no-store"}});
const states = new Set("AL AK AZ AR CA CO CT DE DC FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY AS GU MP PR VI".split(" "));
const text = (v:unknown,min:number,max:number):v is string => typeof v==="string" && v.trim().length>=min && v.trim().length<=max;
function normalizePhone(value:unknown):string|null {
  if (typeof value!=="string" || value.length>25) return null;
  const input=value.trim();
  if (!/^\+?[\d().\s-]+$/.test(input)) return null;
  const digits=input.replace(/\D/g,"");
  if (!input.startsWith("+") && /^\d{10}$/.test(digits)) return "+1"+digits;
  if (/^1\d{10}$/.test(digits)) return "+"+digits;
  return /^\+[1-9]\d{7,14}$/.test(input) ? input : null; // legacy explicitly international callers
}
function canonicalAddress(value:unknown):string|null {
  if (!value || typeof value!=="object" || Array.isArray(value)) return null;
  const a=value as Record<string,unknown>;
  if (!text(a.street,1,180)||!text(a.city,1,80)||!text(a.state,2,2)||!text(a.zip,5,10)) return null;
  const state=a.state.trim().toUpperCase(),zip=a.zip.trim();
  if (!states.has(state)||!/^\d{5}(-\d{4})?$/.test(zip)) return null;
  return `${a.street.trim()}, ${a.city.trim()}, ${state} ${zip}`;
}
function passengerBreakdown(value:unknown):{total:number,note:string}|null {
  if (!value || typeof value!=="object" || Array.isArray(value)) return null;
  const c=value as Record<string,unknown>;
  const counts=[c.adults,c.children,c.elderly];
  if (!counts.every(v=>typeof v==="number"&&Number.isInteger(v)&&v>=0&&v<=8)) return null;
  const total=(counts as number[]).reduce((sum,n)=>sum+n,0);
  if (total<1||total>8) return null;
  return {total,note:`Passenger breakdown: Adults ${c.adults}, Children ${c.children}, Elderly ${c.elderly}.`};
}
Deno.serve(async(req)=>{
  if (!origin || req.headers.get("origin") !== origin) return respond({error:"Origin not allowed"},403);
  const path=new URL(req.url).pathname.replace(/\/$/, "");
  const companiesRoute=path.endsWith("/public-booking/companies")||path==="/companies";
  const bookingRoute=path.endsWith("/public-booking")||path==="";
  if (req.method==="OPTIONS") {
    if (!companiesRoute&&!bookingRoute) return respond({error:"Not found"},404);
    return new Response(null,{status:204,headers:cors});
  }
  if (companiesRoute) {
    if(req.method!=="GET") return respond({error:"Method not allowed"},405);
    // This read-only RPC is intentionally callable with the publishable key.
    // Never use the privileged booking credential to list companies.
    const url=Deno.env.get("SUPABASE_URL");
    const keyName=Deno.env.get("PUBLIC_BOOKING_PUBLISHABLE_KEY_NAME")||"default";
    let publishableKey: string | undefined;
    try {
      const keys=JSON.parse(Deno.env.get("SUPABASE_PUBLISHABLE_KEYS")||"{}");
      const candidate=Object.hasOwn(keys,keyName)?keys[keyName]:undefined;
      if(typeof candidate==="string"&&candidate.startsWith("sb_publishable_")) publishableKey=candidate;
    } catch { /* Fail closed without logging configuration. */ }
    if(!url||!publishableKey) return respond({error:"Online booking is not configured"},503);
    try {
      const rpc=await fetch(url+"/rest/v1/rpc/dispatch_public_companies",{
        method:"POST",headers:{apikey:publishableKey,"Content-Type":"application/json"},body:"{}",signal:AbortSignal.timeout(8000)
      });
      if(!rpc.ok) return respond({error:"Company list unavailable"},502);
      const rows=await rpc.json();
      if(!Array.isArray(rows)||!rows.every(row=>typeof row?.link==="string"&&typeof row?.name==="string")) return respond({error:"Company list unavailable"},502);
      return respond(rows.map(({link,name})=>({link,name})));
    } catch { return respond({error:"Company list unavailable"},502); }
  }
  if(!bookingRoute) return respond({error:"Not found"},404);
  if(req.method!=="POST") return respond({error:"Method not allowed"},405);
  const keyName = Deno.env.get("PUBLIC_BOOKING_SECRET_KEY_NAME") || "default";
  let serviceKey: string | undefined;
  try {
    const secretKeys = JSON.parse(Deno.env.get("SUPABASE_SECRET_KEYS") || "{}");
    const candidate = Object.hasOwn(secretKeys, keyName) ? secretKeys[keyName] : undefined;
    if (typeof candidate === "string" && candidate.startsWith("sb_secret_")) serviceKey = candidate;
  } catch {
    // Never log the dictionary or any secret values.
  }
  const url=Deno.env.get("SUPABASE_URL");
  if(!serviceKey||!url) return respond({error:"Online booking is not configured"},503);
  try {
    const raw=await req.text();
    if(raw.length>12000) return respond({error:"Request too large"},413);
    const body=JSON.parse(raw);
    if(!body || typeof body!=="object" || Array.isArray(body)) return respond({error:"Check your booking details"},400);
    // Optional invisible honeypot. Legitimate public clients leave it empty.
    if(body.website !== undefined && body.website !== "") return respond({error:"Check your booking details"},400);
    const uuid=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
    if(!uuid.test(body.link)||!uuid.test(body.submission)||!text(body.customer,1,100)||!text(body.notes,0,500)||typeof body.call_consent!=="boolean"||(body.round_trip!==undefined&&typeof body.round_trip!=="boolean")) return respond({error:"Check your booking details"},400);
    const phone=normalizePhone(body.phone);
    if(!phone) return respond({error:"Enter a valid U.S. phone number, including the area code."},400);
    const structured=body.pickup_address!==undefined||body.destination_address!==undefined;
    const pickup=structured?canonicalAddress(body.pickup_address):body.pickup;
    const destination=structured?canonicalAddress(body.destination_address):body.destination;
    if(!text(pickup,1,300)||!text(destination,1,300)) return respond({error:"Enter complete pickup and destination addresses with city, state and ZIP code."},400);
    let passengers=body.passengers, breakdownNote="";
    if(body.passenger_counts!==undefined) {
      const breakdown=passengerBreakdown(body.passenger_counts);
      if(!breakdown||(passengers!==undefined&&passengers!==breakdown.total)) return respond({error:"Choose a total of 1 to 8 passengers, counting each person once."},400);
      passengers=breakdown.total;
      breakdownNote=breakdown.note;
    }
    if(!Number.isInteger(passengers)||passengers<1||passengers>8) return respond({error:"Choose a total of 1 to 8 passengers."},400);
    for(const date of [body.pickup_at,body.arrive_by]) if(date!==null&&(!text(date,1,35)||!Number.isFinite(Date.parse(date)))) return respond({error:"Invalid date"},400);
    const roundTripNote="Round trip requested: return to original pickup address.";
    const notes=[body.round_trip?roundTripNote:"",breakdownNote,body.notes.trim()].filter(Boolean).join(" ");
    if(notes.length>500) return respond({error:"Shorten the special instructions to allow room for booking details."},400);
    const rpc=await fetch(url+"/rest/v1/rpc/submit_public_dispatch_booking",{method:"POST",headers:{apikey:serviceKey,"Content-Type":"application/json"},body:JSON.stringify({
      p_link:body.link,p_submission:body.submission,p_customer:body.customer,p_phone:phone,p_pickup:pickup,p_destination:destination,p_pickup_at:body.pickup_at,p_arrive_by:body.arrive_by,p_passengers:passengers,p_notes:notes,p_call_consent:body.call_consent
    }),signal:AbortSignal.timeout(8000)});
    if(!rpc.ok) {
      const error=await rpc.json().catch(()=>null);
      if(rpc.status===429 || (error?.code==="P0001"&&error?.message==="Too many recent requests")) return respond({error:"Too many recent booking requests. Please wait or contact dispatch."},429);
      return respond({error:"Booking could not be accepted. Check the details or contact dispatch."},400);
    }
    return respond({booking_id:await rpc.json()},201);
  } catch {return respond({error:"Unable to submit booking. Try again."},400);}
});
