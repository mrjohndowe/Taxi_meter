const states = new Set("AL AK AZ AR CA CO CT DE DC FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY AS GU MP PR VI".split(" "));
export const roundTripNote = "Round trip requested: return to original pickup address.";

// Keep explicit international numbers valid for old/dispatcher records. The public form
// defaults to the US and accepts ten digits, formatted national numbers or optional +1.
export function normalizeBookingPhone(value) {
  if (typeof value !== "string") return "";
  const input=value.trim();
  if (!/^\+?[\d().\s-]+$/.test(input)) return "";
  const digits=input.replace(/\D/g,"");
  if (!input.startsWith("+") && /^\d{10}$/.test(digits)) return "+1"+digits;
  if (/^1\d{10}$/.test(digits)) return "+"+digits;
  return input.startsWith("+") && /^[1-9]\d{7,14}$/.test(digits) ? "+"+digits : "";
}

export function readPassengerCounts(form) {
  const counts={};
  for (const key of ["adults","children","elderly"]) {
    const value=form.get(key);
    if (typeof value !== "string" || !/^\d+$/.test(value) || Number(value)>8) {
      throw new Error("Enter a whole number from 0 to 8 for each passenger group.");
    }
    counts[key]=Number(value);
  }
  const total=passengerTotal(counts);
  if (total<1 || total>8) throw new Error("Choose a total of 1 to 8 passengers.");
  return counts;
}

export function passengerTotal(counts) { return counts.adults+counts.children+counts.elderly; }
export function bookingNotesPrefix(roundTrip,counts) {
  return [roundTrip?roundTripNote:"",counts?`Passenger breakdown: Adults ${counts.adults}, Children ${counts.children}, Elderly ${counts.elderly}.`:""].filter(Boolean).join(" ");
}

function readAddress(form,prefix) {
  const field=name=>String(form.get(prefix+name)||"").trim();
  const address={street:field("Street"),city:field("City"),state:field("State").toUpperCase(),zip:field("Zip")};
  if (!address.street || address.street.length>180 || !address.city || address.city.length>80 ||
      !states.has(address.state) || !/^\d{5}(-\d{4})?$/.test(address.zip)) {
    throw new Error(`Enter a complete ${prefix} address with city, state and ZIP code.`);
  }
  return address;
}

export function formatAddress(address) { return `${address.street}, ${address.city}, ${address.state} ${address.zip}`; }

export function publicBookingDetails(form) {
  const phone=normalizeBookingPhone(form.get("phone"));
  if (!/^\+1\d{10}$/.test(phone)) throw new Error("Enter a 10-digit U.S. phone number, including the area code.");
  // Retain compatibility during Pages cache rollover. Only the former form has
  // the old single-line pickup/destination and passenger count fields.
  const legacy=!form.has("adults") && form.has("passengers") && form.has("pickup") && form.has("destination");
  const pickup_address=legacy?undefined:readAddress(form,"pickup");
  const destination_address=legacy?undefined:readAddress(form,"destination");
  const pickup=legacy?String(form.get("pickup")||"").trim():formatAddress(pickup_address);
  const destination=legacy?String(form.get("destination")||"").trim():formatAddress(destination_address);
  const passenger_counts=legacy?undefined:readPassengerCounts(form);
  const passengers=legacy?Number(form.get("passengers")):passengerTotal(passenger_counts);
  if (!pickup || !destination || !Number.isInteger(passengers) || passengers<1 || passengers>8) {
    throw new Error("Enter both addresses and a total of 1 to 8 passengers.");
  }
  const round_trip=form.has("roundTrip");
  const notes=String(form.get("notes")||"").trim();
  if ([bookingNotesPrefix(round_trip,passenger_counts),notes].filter(Boolean).join(" ").length>500) {
    throw new Error("Shorten the special instructions.");
  }
  const date=value=>value?new Date(value).toISOString():null;
  return {link:form.get("company"),customer:String(form.get("customer")||"").trim(),phone,
    pickup,destination,pickup_address,destination_address,
    pickup_at:date(form.get("pickupAt")),arrive_by:date(form.get("arriveBy")),passengers,passenger_counts,notes,round_trip,
    call_consent:form.has("callConsent"),website:form.get("bookingWebsite")||""};
}
