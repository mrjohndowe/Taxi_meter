import assert from "node:assert/strict";
import {readFileSync} from "node:fs";
import {normalizeBookingPhone,publicBookingDetails,readPassengerCounts,passengerTotal,bookingNotesPrefix} from "../../../dispatch/public-booking-details.js";

const form=new FormData();
const fields={company:"company-id",customer:" Rider ",phone:"(719) 555-0123",
  pickupStreet:"123 Main St",pickupCity:"Pueblo",pickupState:"CO",pickupZip:"81003",
  destinationStreet:"456 Oak St",destinationCity:"Colorado Springs",destinationState:"CO",destinationZip:"80903-1234",
  adults:"2",children:"1",elderly:"1",notes:"Please call on arrival",pickupAt:"",arriveBy:"",roundTrip:"on"};
for (const [key,value] of Object.entries(fields)) form.set(key,value);
let details=publicBookingDetails(form);
assert.equal(details.phone,"+17195550123");
assert.equal(details.pickup,"123 Main St, Pueblo, CO 81003");
assert.equal(details.destination,"456 Oak St, Colorado Springs, CO 80903-1234");
assert.equal(details.passengers,4);
assert.deepEqual(details.passenger_counts,{adults:2,children:1,elderly:1});
assert.equal(details.notes,"Please call on arrival");
assert.equal(details.round_trip,true);
assert.equal(details.pickup_at,null);
assert.equal(details.arrive_by,null);
assert.equal(details.call_consent,false);
assert.equal(normalizeBookingPhone("7195550123"),"+17195550123");
assert.equal(normalizeBookingPhone("1-719-555-0123"),"+17195550123");
assert.equal(normalizeBookingPhone("abc7195550123"),"");
assert.equal(normalizeBookingPhone("+442071234567"),"+442071234567"); // existing dispatcher record
assert.equal(passengerTotal(readPassengerCounts(form)),4);
assert.match(bookingNotesPrefix(true,details.passenger_counts),/Adults 2, Children 1, Elderly 1/);
for (const [field,value] of [
  ["phone","123"],["phone","+442071234567"],["pickupCity",""],["destinationZip","123"],
  ["destinationState","XX"],["adults","-1"],["adults","2.5"],["adults","8"],
  ["children",""],["notes","a".repeat(490)],
]) {
  form.set(field,value);
  assert.throws(()=>publicBookingDetails(form),undefined,field+" must be validated");
  form.set(field,fields[field]);
}
for(const key of ["adults","children","elderly"]) form.set(key,"0");
assert.throws(()=>publicBookingDetails(form),/1 to 8/);
form.set("elderly","1");
assert.equal(publicBookingDetails(form).passengers,1);
form.delete("roundTrip");
assert.equal(publicBookingDetails(form).round_trip,false);

const legacy=new FormData();
for (const [key,value] of Object.entries({company:"company-id",customer:"Rider",phone:"7195550123",pickup:"Old pickup",destination:"Old destination",passengers:"2",notes:""})) legacy.set(key,value);
assert.equal(publicBookingDetails(legacy).passengers,2);
assert.equal(publicBookingDetails(legacy).pickup,"Old pickup");
assert.equal(publicBookingDetails(legacy).passenger_counts,undefined);
const html=readFileSync(new URL("../../../dispatch/index.html",import.meta.url),"utf8");
const publicForm=html.split('id="public-booking-form"')[1].split("</form>")[0];
assert.match(publicForm,/autocomplete="tel-national"/);
assert.doesNotMatch(publicForm,/including country code/);
for(const name of ["pickupStreet","pickupCity","pickupState","pickupZip","destinationStreet","destinationCity","destinationState","destinationZip","adults","children","elderly"]) assert.match(publicForm,new RegExp('name="'+name+'"'));
assert.match(publicForm,/id="public-passenger-total"/);
assert.match(publicForm,/name="adults"[^>]*value="1"/);
assert.match(publicForm,/name="children"[^>]*value="0"/);
assert.match(publicForm,/name="elderly"[^>]*value="0"/);
console.log("PASS: booking form phone, addresses, passenger count and validation.");
