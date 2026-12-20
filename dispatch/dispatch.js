const el = (id) => document.getElementById(id);
const lifeMs = 90000;
const labels = { available: "Available", on_hire: "On hire", offline: "Offline" };
const markerColors = { available: "#3cdbac", on_hire: "#ffc66e" };
const connection = el("login");
let project = null;
let account = null;
let driverRegistrationAttempt = null;
let removingBooking = null;
let bookingPage = 0;
let bookingListRequest = 0;
let session = null;
let renewal = null;
let timer = null;
let refreshing = false;
let roster = [];
let removing = null;
let keyChange = null;
let keyListRequest = 0;
let map = null;
let markers = new Map();
let firstFit = true;
const bookingForm = el("booking-form");
let bookingAttempt;

function message(target, text) {
  target.hidden = !text;
  target.textContent = text || "";
}

function node(tag, className, text) {
  const element = document.createElement(tag);
  if (className) element.className = className;
  if (text) element.textContent = text;
  return element;
}

function projectSettings() {
  const projectUrl = document.querySelector('meta[name="dispatch-supabase-url"]').content;
  const key = document.querySelector('meta[name="dispatch-supabase-publishable-key"]').content;
  if (!projectUrl || !key) throw new Error("Dispatch has not been configured. Contact the site administrator.");
  const url = new URL(projectUrl);
  if (url.protocol !== "https:" || !/^[a-z0-9-]+\.supabase\.co$/.test(url.hostname)
      || url.username || url.password || url.port || url.pathname !== "/" || url.search || url.hash) {
    throw new Error("Enter the HTTPS URL of your hosted Supabase project.");
  }
  if (!/^sb_publishable_[A-Za-z0-9_-]{12,200}$/.test(key)) {
    throw new Error("Enter the project’s publishable key.");
  }
  return { url: url.origin, key };
}

async function request(config, path, { token, method = "GET", body } = {}) {
  const headers = { apikey: config.key, Accept: "application/json" };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body) headers["Content-Type"] = "application/json";
  const response = await fetch(config.url + path, {
    method, headers, body: body ? JSON.stringify(body) : undefined, signal: AbortSignal.timeout(10000),
  });
  const data = await response.json().catch(() => null);
  if (!response.ok) throw Object.assign(new Error(data?.message || data?.msg || "Could not reach the dispatch service."), { status: response.status });
  return data;
}

function readSession(auth) {
  if (!auth?.access_token || !auth.refresh_token) throw new Error("The dispatch service returned an invalid login.");
  return { token: auth.access_token, refreshToken: auth.refresh_token, until: Date.now() + auth.expires_in * 1000 };
}

async function authorized(path, options) {
  const config = project;
  let current = session;
  if (!current || !config) throw new Error("Sign in to use dispatch.");
  if (Date.now() >= current.until - 30000) {
    if (renewal?.session !== current) {
      const original = current;
      const pending = { session: original };
      renewal = pending;
      pending.promise = request(config, "/auth/v1/token?grant_type=refresh_token", {
        method: "POST", body: { refresh_token: original.refreshToken },
      }).then((data) => {
        if (session !== original) throw new Error("Sign in again.");
        return session = readSession(data);
      }).catch((error) => {
        if (session === original && [400, 401, 403].includes(error.status)) signOut("Your session expired. Sign in again.");
        throw error;
      }).finally(() => {
        if (renewal === pending) renewal = null;
      });
    }
    current = await renewal.promise;
  }
  return request(config, path, { ...options, token: current.token });
}

function records() {
  return "/rest/v1/dispatch_drivers?select=id,name,vehicle,status,latitude,longitude,accuracy_m,updated_at&order=name.asc";
}

async function openSession(config, auth) {
  session = readSession(auth);
  project = config;
  try {
    await refreshAccount();
  } catch (error) {
    signOut();
    throw error;
  }
}

async function refreshAccount() {
  const config = project;
  const profile = await authorized("/rest/v1/rpc/dispatch_account", { method: "POST", body: {} });
  if (project !== config) return;
  account = profile;
  el("connect").hidden = true;
  el("public-booking").hidden = true;
  el("sign-out").hidden = false;
  el("account-setup").hidden = Boolean(account.role);
  el("driver-account").hidden = account.role !== "driver";
  if (account.role === "driver") {
    el("driver-company").textContent = account.company ? account.driver + " · " + account.company : "Your dispatcher can restore access to their fleet.";
  }
  if (account.role === "dispatcher") {
    el("fleet-company").textContent = account.company;
    showDispatchPage();
    initializeMap();
    refresh();
  }
}

const register = el("register-account");
el("open-register").addEventListener("click", () => {
  register.reset();
  register.elements.email.value = connection.elements.email.value;
  message(el("register-error"), "");
  el("register-dialog").showModal();
});

register.addEventListener("submit", async (event) => {
  event.preventDefault();
  event.submitter.disabled = true;
  message(el("register-error"), "");
  try {
    const config = projectSettings();
    const email = register.elements.email.value.trim();
    const auth = await request(config, "/auth/v1/signup", { method: "POST", body: { email, password: register.elements.password.value } });
    if (auth?.access_token) await openSession(config, auth);
    else {
      connection.elements.email.value = email;
      message(el("login-notice"), "Check your email to confirm your account, then sign in.");
    }
    register.reset();
    el("register-dialog").close();
  } catch (error) {
    message(el("register-error"), error.message);
  } finally {
    event.submitter.disabled = false;
  }
});

const confirmation = new URLSearchParams(location.hash.slice(1));
if (confirmation.has("access_token") || confirmation.has("error_code")) {
  history.replaceState(null, "", location.pathname + location.search);
  message(el("login-notice"), confirmation.has("error_code")
    ? "The confirmation link could not be used. Request a new one by registering again."
    : "Email confirmed. Sign in to set up your account.");
}

connection.addEventListener("submit", async (event) => {
  event.preventDefault();
  event.submitter.disabled = true;
  message(el("login-error"), "");
  message(el("login-notice"), "");
  try {
    const config = projectSettings();
    const auth = await request(config, "/auth/v1/token?grant_type=password", {
      method: "POST", body: { email: connection.elements.email.value.trim(), password: connection.elements.password.value },
    });
    connection.elements.password.value = "";
    await openSession(config, auth);
  } catch (error) {
    message(el("login-error"), error.message);
  } finally {
    event.submitter.disabled = false;
  }
});

function selectRegistration(role) {
  el("register-company").hidden = role !== "dispatcher";
  el("register-driver").hidden = role !== "driver";
  message(el("setup-error"), "");
}
el("choose-dispatcher").addEventListener("click", () => selectRegistration("dispatcher"));
el("choose-driver").addEventListener("click", () => selectRegistration("driver"));

el("register-company").addEventListener("submit", async (event) => {
  event.preventDefault();
  event.submitter.disabled = true;
  message(el("setup-error"), "");
  try {
    const name = new FormData(event.currentTarget).get("company").trim();
    if (!name) throw new Error("Enter a company name.");
    await authorized("/rest/v1/rpc/register_dispatch_company", { method: "POST", body: { p_name: name } });
    await refreshAccount();
  } catch (error) {
    if (project) message(el("setup-error"), error.message);
  } finally {
    event.submitter.disabled = false;
  }
});

el("register-driver").addEventListener("submit", async (event) => {
  event.preventDefault();
  event.submitter.disabled = true;
  message(el("setup-error"), "");
  const config = project;
  try {
    const fields = new FormData(event.currentTarget);
    const body = { p_invite: fields.get("invite").trim().toLowerCase(),
      p_name: fields.get("name").trim(), p_vehicle: fields.get("vehicle").trim() };
    if (!body.p_name) throw new Error("Enter your driver name.");
    if (!driverRegistrationAttempt) driverRegistrationAttempt = newDriverToken();
    await authorized("/rest/v1/rpc/register_dispatch_driver", { method: "POST", body: { ...body, p_token: driverRegistrationAttempt } });
    const token = driverRegistrationAttempt;
    if (project !== config) return;
    await refreshAccount();
    if (project !== config) return;
    driverRegistrationAttempt = null;
    showPairCode(config, token);
  } catch (error) {
    if (project === config) message(el("setup-error"), error.message);
  } finally {
    event.submitter.disabled = false;
  }
});

function signOut(reason = "") {
  if (timer) clearTimeout(timer);
  session = null;
  renewal = null;
  project = null;
  account = null;
  driverRegistrationAttempt = null;
  removingBooking = null;
  bookingPage = 0;
  bookingListRequest++;
  el("newer-bookings").hidden = true;
  el("older-bookings").hidden = true;
  selectRegistration(null);
  el("register-company").reset();
  el("register-driver").reset();
  el("account-setup").hidden = true;
  el("driver-account").hidden = true;
  roster = [];
  bookingAttempt = null;
  bookingForm.reset();
  el("booking-deliveries").replaceChildren();
  el("public-requests").replaceChildren(); el("public-link").value=""; el("public-link-label").hidden=true; showAiSecret(null);
  removing = null;
  keyChange = null;
  keyListRequest++;
  el("driver-key-list").replaceChildren();
  firstFit = true;
  el("filter").value = "";
  render();
  for (const dialog of document.querySelectorAll("dialog[open]")) dialog.close();
  el("dashboard").hidden = true;
  el("driver-keys").hidden = true;
  el("sign-out").hidden = true;
  el("connect").hidden = false;
  el("public-booking").hidden = false;
  message(el("login-error"), reason);
}

el("sign-out").addEventListener("click", () => {
  const config = project;
  const token = session?.token;
  signOut();
  if (config && token) request(config, "/auth/v1/logout?scope=local", { token, method: "POST" }).catch(() => {});
});

function showDispatchPage() {
  if (account?.role !== "dispatcher") return;
  const keys = location.hash === "#driver-keys";
  el("dashboard").hidden = keys;
  el("driver-keys").hidden = !keys;
  if (keys) {
    el("driver-keys-title").focus();
    refreshDriverKeys();
  } else {
    map?.invalidateSize({ pan: false });
  }
}

window.addEventListener("hashchange", showDispatchPage);
el("open-driver-keys").addEventListener("click", () => { location.hash = "driver-keys"; });
el("back-to-fleet").addEventListener("click", () => { location.hash = ""; });

el("open-company-invite").addEventListener("click", () => {
  el("company-invite-value").value = "";
  el("company-invite-result").hidden = true;
  message(el("company-invite-error"), "");
  el("company-invite-dialog").showModal();
});

el("company-invite-dialog").addEventListener("close", () => {
  el("company-invite-value").value = "";
  el("company-invite-result").hidden = true;
});

el("company-invite-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  event.submitter.disabled = true;
  const config = project;
  message(el("company-invite-error"), "");
  try {
    const invite = newDriverToken(16);
    await authorized("/rest/v1/rpc/set_dispatch_company_invite", { method: "POST", body: { p_invite: invite } });
    if (project !== config) return;
    if (!el("company-invite-dialog").open) el("company-invite-dialog").showModal();
    el("company-invite-value").value = invite;
    el("company-invite-result").hidden = false;
    el("company-invite-value").select();
  } catch (error) {
    if (project === config) message(el("company-invite-error"), error.message);
  } finally {
    event.submitter.disabled = false;
  }
});

async function refreshDriverKeys() {
  if (el("driver-keys").hidden) return;
  const config = project;
  const requestId = ++keyListRequest;
  const list = el("driver-key-list");
  list.replaceChildren();
  message(el("driver-keys-status"), "Loading driver keys.");
  try {
    const rows = await authorized("/rest/v1/rpc/list_dispatch_driver_keys", { method: "POST", body: {} });
    if (project !== config || requestId !== keyListRequest) return;
    for (const driver of rows) {
      const item = node("li", "driver-key-row");
      const detail = node("div", "");
      detail.append(node("strong", "", driver.name));
      const status = driver.active ? "Active" : "Revoked";
      const updated = driver.key_updated_at ? " · " + new Date(driver.key_updated_at).toLocaleString() : "";
      detail.append(node("small", "", (driver.vehicle ? driver.vehicle + " · " : "") + status + updated));
      const actions = node("div", "dialog-actions");
      const issue = node("button", "button secondary", driver.active ? "Rotate key" : "Issue key");
      issue.addEventListener("click", () => confirmKeyChange(driver, false));
      actions.append(issue);
      if (driver.active) {
        const revoke = node("button", "button secondary", "Revoke key");
        revoke.addEventListener("click", () => confirmKeyChange(driver, true));
        actions.append(revoke);
      }
      item.append(detail, actions);
      list.append(item);
    }
    message(el("driver-keys-status"), rows.length ? "" : "Add a driver to issue their first key.");
  } catch {
    if (project === config && requestId === keyListRequest) {
      message(el("driver-keys-status"), "Could not load driver keys. Check your connection and run the current dispatch database setup.");
    }
  }
}

function confirmKeyChange(driver, revoke) {
  keyChange = { driver, revoke };
  const title = revoke ? "Revoke key" : driver.active ? "Rotate key" : "Issue key";
  el("driver-key-title").textContent = title;
  el("confirm-driver-key").textContent = title;
  el("driver-key-message").textContent = revoke
    ? `${driver.name} will stop receiving bookings and reporting location until paired again. Their driver profile and bookings will be saved.`
    : driver.active ? `${driver.name}'s current key will stop working. Send the new code to reconnect their phone.`
      : `Create a pairing code for ${driver.name}.`;
  message(el("driver-key-error"), "");
  el("driver-key-dialog").showModal();
}

el("driver-key-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!keyChange) return;
  const config = project;
  const { driver, revoke } = keyChange;
  const button = event.submitter;
  button.disabled = true;
  message(el("driver-key-error"), "");
  try {
    const token = revoke ? null : newDriverToken();
    await authorized("/rest/v1/rpc/set_dispatch_driver_key", { method: "POST", body: { p_driver_id: driver.id, p_token: token } });
    if (project !== config) return;
    el("driver-key-dialog").close();
    if (token) showPairCode(config, token);
    refreshDriverKeys();
    refresh();
  } catch (error) {
    if (project === config) message(el("driver-key-error"), error.message);
  } finally {
    button.disabled = false;
  }
});

async function refresh() {
  clearTimeout(timer);
  const config = project;
  if (!config) return;
  if (refreshing) {
    timer = setTimeout(refresh, 500);
    return;
  }
  refreshing = true;
  try {
    const rows = await authorized(records());
    if (project !== config) return;
    roster = rows;
    refreshBookings(config);
    refreshPublicRequests(config);
    el("sync").textContent = `Updated at ${new Intl.DateTimeFormat(undefined, { timeStyle: "medium" }).format(new Date())}`;
  } catch {
    if (project === config) el("sync").textContent = "Connection interrupted. Retrying…";
  } finally {
    refreshing = false;
    if (project === config) {
      render();
      timer = setTimeout(refresh, 10000);
    }
  }
}

async function refreshBookings(config) {
  const requestId = ++bookingListRequest;
  try {
    const rows = await authorized(`/rest/v1/dispatch_bookings?select=id,driver_id,customer,phone,pickup,destination,drive_minutes,revision,pickup_at,arrive_by,created_at,delivered_at&order=created_at.desc,id.desc&limit=11&offset=${bookingPage * 10}`);
    if (project !== config || requestId !== bookingListRequest) return;
    if (!rows.length && bookingPage > 0) {
      bookingPage--;
      refreshBookings(config);
    refreshPublicRequests(config);
      return;
    }
    el("newer-bookings").hidden = bookingPage === 0;
    el("older-bookings").hidden = rows.length <= 10;
    el("booking-deliveries").replaceChildren(...rows.slice(0, 10).map((booking) => {
      const driver = roster.find((entry) => entry.id === booking.driver_id);
      const time = new Date(booking.pickup_at).toLocaleString();
      const arrival = booking.arrive_by ? ` · Arrive by ${new Date(booking.arrive_by).toLocaleString()}` : "";
      const entry = node("li", "");
      entry.append(node("span", "", `${booking.customer} · ${driver?.name ?? "Driver"} · ${time}${arrival} · ${booking.delivered_at ? "Delivered to phone" : "Waiting for driver"}`));
      const remove = node("button", "button secondary", "Remove");
      remove.setAttribute("aria-label", `Remove booking for ${booking.customer}`);
      remove.addEventListener("click", () => {
        removingBooking = booking;
        el("remove-booking-message").textContent = booking.delivered_at
          ? `Remove the booking for ${booking.customer} from dispatch? Ask the driver to cancel the copy on their phone.`
          : `Remove the booking for ${booking.customer} from dispatch and stop pending delivery?`;
        message(el("remove-booking-error"), "");
        el("remove-booking-dialog").showModal();
      });
      const edit = node("button", "button secondary", "Edit");
      edit.addEventListener("click", () => openExistingBooking(booking));
      entry.append(edit, remove);
      return entry;
    }));
    message(el("booking-status"), rows.length ? "" : "No bookings sent yet.");
  } catch {
    if (project === config && requestId === bookingListRequest) message(el("booking-status"), "Booking status is unavailable. Check the dispatch database setup and connection.");
  }
}

el("newer-bookings").addEventListener("click", () => { bookingPage = Math.max(0, bookingPage - 1); refreshBookings(project); });
el("older-bookings").addEventListener("click", () => { bookingPage++; refreshBookings(project); });

el("remove-booking-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!removingBooking) return;
  const config = project;
  const booking = removingBooking;
  event.submitter.disabled = true;
  try {
    await authorized(`/rest/v1/dispatch_bookings?id=eq.${encodeURIComponent(booking.id)}`, { method: "DELETE" });
    if (project !== config) return;
    removingBooking = null;
    el("remove-booking-dialog").close();
    refreshBookings(config);
    refreshPublicRequests(config);
  } catch (error) {
    if (project === config) message(el("remove-booking-error"), error.message);
  } finally {
    event.submitter.disabled = false;
  }
});

el("new-booking").addEventListener("click", () => {
  const driver = bookingForm.elements.driver;
  const selected = driver.value;
  driver.replaceChildren(new Option("Choose a driver", ""), ...roster.map((entry) => new Option(entry.name, entry.id)));
  if (roster.some((entry) => entry.id === selected)) driver.value = selected;
  message(el("booking-error"), roster.length ? "" : "Add a driver before sending a booking.");
  el("booking-dialog").showModal();
});

const { time: pickupTime, arriveBy: arrivalTime, tripMinutes } = bookingForm.elements;
const minute = 60_000;
let tripTimeAnchor = pickupTime;

function localDateTime(timestamp) {
  const date = new Date(timestamp);
  const part = (value, digits = 2) => String(value).padStart(digits, "0");
  return `${part(date.getFullYear(), 4)}-${part(date.getMonth() + 1)}-${part(date.getDate())}T${part(date.getHours())}:${part(date.getMinutes())}`;
}

function syncTripTimes() {
  const duration = tripMinutes.valueAsNumber;
  const start = new Date(tripTimeAnchor.value).getTime();
  if (!tripMinutes.validity.valid || !Number.isFinite(duration) || !Number.isFinite(start)) return;
  const fromPickup = tripTimeAnchor === pickupTime;
  const updated = start + (fromPickup ? 1 : -1) * duration * minute;
  if (Number.isFinite(new Date(updated).getTime())) {
    (fromPickup ? arrivalTime : pickupTime).value = localDateTime(updated);
  }
}

for (const field of [pickupTime, arrivalTime]) {
  field.addEventListener("change", () => {
    tripTimeAnchor = field;
    if (!field.value) {
      tripMinutes.value = "";
    } else if (tripMinutes.value) {
      syncTripTimes();
    } else {
      const elapsed = (new Date(arrivalTime.value) - new Date(pickupTime.value)) / minute;
      if (elapsed > 0) tripMinutes.value = elapsed;
    }
  });
}
tripMinutes.addEventListener("input", () => {
  if (!tripTimeAnchor.value) tripTimeAnchor = pickupTime.value ? pickupTime : arrivalTime;
  syncTripTimes();
});
bookingForm.addEventListener("reset", () => { tripTimeAnchor = pickupTime; });

bookingForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  const config = project;
  const data = new FormData(bookingForm);
  const date = new Date(data.get("time"));
  const customer = data.get("customer").trim();
  const pickup = data.get("pickup").trim();
  const destination = data.get("destination").trim();
  const arriveBy = data.get("arriveBy") ? new Date(data.get("arriveBy")) : null;
  if (!customer || !pickup || !Number.isFinite(date.getTime()) || (!editingDispatchBooking && date <= new Date())) {
    message(el("booking-error"), "Enter the customer name, pickup address, and a future pickup time.");
    return;
  }
  if (arriveBy && (!destination || !Number.isFinite(arriveBy.getTime()) || arriveBy <= date)) {
    message(el("booking-error"), "Enter a destination and an arrival deadline after pickup.");
    return;
  }
  const fields = { p_driver_id: data.get("driver"), p_customer: customer, p_phone: data.get("phone").trim(),
    p_pickup: pickup, p_destination: destination, p_pickup_at: date.toISOString(),
    p_drive_minutes: Number(data.get("drive")), p_arrive_by: arriveBy?.toISOString() ?? null };
  const fingerprint = JSON.stringify(fields);
  if (bookingAttempt?.fingerprint !== fingerprint) bookingAttempt = { fingerprint, id: crypto.randomUUID() };
  event.submitter.disabled = true;
  message(el("booking-error"), "");
  try {
    if(editingDispatchBooking) await rpc("edit_dispatch_booking",{p_id:editingDispatchBooking.id,p_revision:editingDispatchBooking.revision,...fields});
    else await authorized("/rest/v1/rpc/send_dispatch_booking", { method: "POST", body: { p_id: bookingAttempt.id, ...fields } });
    if (project !== config) return;
    bookingAttempt = null;
    bookingForm.reset();
    el("booking-dialog").close();
    bookingPage = 0;
    refreshBookings(config);
    refreshPublicRequests(config);
  } catch (error) {
    if (project === config) message(el("booking-error"), error.message);
  } finally {
    event.submitter.disabled = false;
  }
});

function position(driver) {
  return Number.isFinite(driver.latitude) && Number.isFinite(driver.longitude)
    ? [driver.latitude, driver.longitude] : null;
}

function age(driver) {
  return driver.updated_at ? Math.max(0, Date.now() - Date.parse(driver.updated_at)) : Infinity;
}

function fleetStatus(driver) {
  if (!position(driver) || driver.status === "offline" || !Number.isFinite(age(driver))) return "offline";
  return age(driver) >= lifeMs ? "stale" : driver.status;
}

function freshness(driver, status) {
  if (!driver.updated_at) return "Never shared";
  const seconds = Math.floor(age(driver) / 1000);
  if (status === "offline") return "Sharing off";
  if (seconds < 10) return "Just now";
  if (seconds < 60) return `${seconds} sec ago`;
  return `${Math.floor(seconds / 60)} min ago`;
}

function render() {
  const filter = el("filter").value.trim().toLowerCase();
  const list = el("driver-list");
  const focused = list.contains(document.activeElement) ? document.activeElement.dataset.focus : null;
  const counts = { available: 0, on_hire: 0, offline: 0 };
  const visible = [];
  const fragment = document.createDocumentFragment();
  for (const driver of roster) {
    const status = fleetStatus(driver);
    counts[status === "stale" ? "offline" : status]++;
    if (status === "available" || status === "on_hire") visible.push({ driver, status });
    if (!`${driver.name} ${driver.vehicle}`.toLowerCase().includes(filter)) continue;
    const row = node("li", "driver");
    const details = node("button", "driver-info");
    details.type = "button";
    details.dataset.focus = `${driver.id}-map`;
    details.disabled = !position(driver) || status === "stale" || status === "offline" || !map;
    details.append(node("strong", "", driver.name), node("small", "", driver.vehicle || "Taxi Meter driver"));
    details.addEventListener("click", () => {
      map.setView(position(driver), Math.max(map.getZoom(), 15));
      markers.get(driver.id)?.openPopup();
    });
    const info = node("div", "driver-meta");
    info.append(node("span", `indicator ${status}`, labels[status] || "Stale"), node("small", "", freshness(driver, status)));
    const remove = node("button", "remove-driver", "×");
    remove.type = "button";
    remove.dataset.focus = `${driver.id}-remove`;
    remove.setAttribute("aria-label", `Remove ${driver.name}`);
    remove.addEventListener("click", () => {
      removing = driver;
      el("remove-message").textContent = `${driver.name}’s pairing code will stop working and the driver will disappear from this fleet.`;
      message(el("remove-error"), "");
      el("remove-dialog").showModal();
    });
    row.append(details, info, remove);
    fragment.append(row);
  }
  if (!fragment.childNodes.length) fragment.append(node("li", "empty", filter ? "No matching drivers." : "Add a driver to get started."));
  list.replaceChildren(fragment);
  if (focused) Array.from(list.querySelectorAll("[data-focus]")).find((item) => item.dataset.focus === focused)?.focus({ preventScroll: true });
  el("count-all").textContent = roster.length;
  for (const status of Object.keys(counts)) el(`count-${status}`).textContent = counts[status];
  updateMap(visible);
}

function initializeMap() {
  if (map) {
    map.invalidateSize();
    return;
  }
  if (!window.L) {
    message(el("map-message"), "The map library did not load. Driver status is still available.");
    return;
  }
  map = L.map("map", { zoomControl: false, preferCanvas: true }).setView([38.2544, -104.6091], 11);
  L.control.zoom({ position: "bottomright" }).addTo(map);
  L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
    maxZoom: 19, attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>',
  }).addTo(map);
  new ResizeObserver(() => map.invalidateSize({ pan: false })).observe(el("map"));
}

function updateMap(visible) {
  if (!map) return;
  const next = new Map();
  for (const { driver, status } of visible) {
    const location = position(driver);
    const color = markerColors[status];
    let marker = markers.get(driver.id);
    if (!marker) marker = L.circleMarker(location, { radius: 8, weight: 2, fillOpacity: .9 }).addTo(map);
    marker.setLatLng(location).setStyle({ color: "#101820", fillColor: color });
    const detail = node("div", "map-popup");
    detail.append(node("strong", "", driver.name), node("span", "", `${labels[status]} · ±${Math.round(driver.accuracy_m)} m`));
    if (marker.getPopup()) marker.setPopupContent(detail);
    else marker.bindPopup(detail);
    next.set(driver.id, marker);
  }
  for (const [id, marker] of markers) if (!next.has(id)) marker.remove();
  markers = next;
  message(el("map-message"), visible.length ? "" : "Waiting for a driver to share a GPS fix.");
  el("fit").hidden = !visible.length;
  if (firstFit && visible.length) {
    fitDrivers();
    firstFit = false;
  }
}

function fitDrivers() {
  if (map && markers.size) map.fitBounds(L.latLngBounds([...markers.values()].map((marker) => marker.getLatLng())), { padding: [55, 55], maxZoom: 14 });
}

el("fit").addEventListener("click", fitDrivers);
el("filter").addEventListener("input", render);
function openAddDriver() {
  el("pair-form").reset();
  el("pair-code").value = "";
  el("pair-form").hidden = false;
  el("pair-result").hidden = true;
  el("copy").textContent = "Copy code";
  message(el("pair-error"), "");
  el("pair-dialog").showModal();
}
el("add-driver").addEventListener("click", openAddDriver);
el("add-driver-from-keys").addEventListener("click", openAddDriver);

function newDriverToken(bytes = 32) {
  return Array.from(crypto.getRandomValues(new Uint8Array(bytes)), (part) => part.toString(16).padStart(2, "0")).join("");
}

function showPairCode(config, token) {
  el("pair-code").value = JSON.stringify({ url: config.url, key: config.key, token });
  el("pair-form").hidden = true;
  el("pair-result").hidden = false;
  el("copy").textContent = "Copy code";
  if (!el("pair-dialog").open) el("pair-dialog").showModal();
  el("pair-code").focus();
}

el("pair-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const config = project;
  const button = event.submitter;
  button.disabled = true;
  message(el("pair-error"), "");
  try {
    const form = new FormData(event.currentTarget);
    const name = form.get("name").trim();
    if (!name) throw new Error("Enter a driver name.");
    const token = newDriverToken();
    await authorized("/rest/v1/rpc/provision_dispatch_driver", { method: "POST", body: {
      p_name: name, p_vehicle: form.get("vehicle").trim(), p_token: token,
    } });
    if (project !== config) return;
    showPairCode(config, token);
    refreshDriverKeys();
    refresh();
  } catch (error) {
    if (project === config) message(el("pair-error"), error.message);
  } finally {
    button.disabled = false;
  }
});

el("pair-dialog").addEventListener("close", () => { el("pair-code").value = ""; });
el("copy").addEventListener("click", async () => {
  el("pair-code").select();
  try {
    await navigator.clipboard.writeText(el("pair-code").value);
    el("copy").textContent = "Copied";
  } catch {
    el("copy").textContent = "Code selected";
  }
});

el("remove-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!removing) return;
  const button = event.submitter;
  button.disabled = true;
  try {
    await authorized(`/rest/v1/dispatch_drivers?id=eq.${encodeURIComponent(removing.id)}`, { method: "DELETE" });
    el("remove-dialog").close();
    refresh();
  } catch (error) {
    message(el("remove-error"), error.message);
  } finally {
    button.disabled = false;
  }
});

for (const button of document.querySelectorAll(".close")) button.addEventListener("click", () => button.closest("dialog").close());

const publicForm = el("public-booking-form");
let guestAttempt = null;
let captchaWidget = null;
let captchaToken = "";
let guestSubmitting = false;
let captchaLoading = false;
function setCaptchaToken(token = "") {
  captchaToken = token;
  publicForm.querySelector('button[type="submit"]').disabled = guestSubmitting || !captchaToken;
}
function captchaStatus(text, showRetry = false) {
  el("public-captcha-status").textContent = text;
  const retry = el("public-captcha-retry");
  retry.hidden = !showRetry;
  retry.disabled = guestSubmitting || captchaLoading;
}
function captchaError(code) {
  const id = String(code ?? "").replace(/[^0-9]/g, "").slice(0, 12);
  const messages = {
    "110100": "The security site key is invalid. Contact dispatch.",
    "110110": "The security site key was not found. Contact dispatch.",
    "110200": "This booking website is not an authorized Turnstile hostname. Contact dispatch.",
    "110600": "The security check timed out. Check your device clock and retry.",
    "110620": "The security check timed out. Please retry.",
    "200100": "Check your device clock and clear the page cache, then retry.",
    "200500": "Cloudflare could not load its security check. Try another browser or network; check whether a VPN or content blocker is interfering.",
    "400020": "The security site key is invalid. Contact dispatch.",
    "400021": "The security site key does not match the site's region. Contact dispatch.",
    "400070": "The security site key is disabled. Contact dispatch."
  };
  return (messages[id] || "Security check failed. Retry or try a different browser or network.") + (id ? " (Code " + id + ")" : "");
}
function retryGuestCaptcha() {
  if (guestSubmitting || captchaLoading) return;
  setCaptchaToken();
  captchaStatus("Loading security check...");
  if (captchaWidget !== null && window.turnstile) {
    try {
      window.turnstile.reset(captchaWidget);
      return;
    } catch {
      try { window.turnstile.remove(captchaWidget); } catch {}
      captchaWidget = null;
    }
  }
  loadGuestCaptcha();
}
function loadGuestCaptcha() {
  const sitekey = document.querySelector('meta[name="dispatch-turnstile-site-key"]')?.content;
  if (!sitekey) { captchaStatus("Online booking security is not configured. Contact dispatch."); return; }
  if (captchaLoading || captchaWidget !== null) return;
  captchaLoading = true;
  setCaptchaToken();
  captchaStatus("Loading security check...");
  const render = () => {
    captchaLoading = false;
    try {
      captchaWidget = window.turnstile.render("#public-captcha", {
        sitekey, action: "ride_booking", theme: "auto", size: "flexible", retry: "auto", "retry-interval": 8000,
        callback: token => { setCaptchaToken(token); captchaStatus(""); },
        "expired-callback": () => { setCaptchaToken(); captchaStatus("Security check expired. Please retry.", true); },
        "timeout-callback": () => { setCaptchaToken(); captchaStatus("Security check timed out. Please retry.", true); },
        "unsupported-callback": () => { setCaptchaToken(); captchaStatus("This browser is not supported by the security check. Try a current browser.", true); },
        "error-callback": code => { setCaptchaToken(); captchaStatus(captchaError(code), true); return true; }
      });
    } catch {
      setCaptchaToken();
      captchaStatus("Security check could not start. Retry or reload the page.", true);
    }
  };
  if (window.turnstile) { render(); return; }
  const script = document.createElement("script");
  script.src = "https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit";
  script.async = true;
  script.onload = render;
  script.onerror = () => {
    captchaLoading = false;
    script.remove();
    setCaptchaToken();
    captchaStatus("Cloudflare's security script could not load. Check your connection or content blocker, then retry.", true);
  };
  document.head.append(script);
}
el("public-captcha-retry").addEventListener("click", retryGuestCaptcha);

function guestPhone(value) {
  const phone = value.replace(/[^\d+]/g,"");
  return /^\d{10}$/.test(phone) ? "+1"+phone : phone;
}
function guestStatus(message) { el("public-booking-status").textContent = message; }
async function loadGuestCompanies() {
  try {
    const config = projectSettings();
    const companyResult = await request(config,"/functions/v1/public-booking/companies");
    const companies = Array.isArray(companyResult) ? companyResult : companyResult?.companies;
    if (!Array.isArray(companies) || !companies.every(c => typeof c?.name === "string" && typeof c?.link === "string")) throw new Error("Company list unavailable.");
    publicForm.elements.company.replaceChildren(new Option("Choose your taxi company",""),...companies.map(c=>new Option(c.name,c.link)));
    const chosen = new URLSearchParams(location.search).get("company");
    if(companies.some(c=>c.link===chosen)) publicForm.elements.company.value=chosen;
    if(!companies.length) guestStatus("No companies currently accept online bookings.");
    loadGuestCaptcha();
  } catch(error){guestStatus(error.message);}
}
publicForm.addEventListener("submit",async event=>{
  event.preventDefault();
  if(!captchaToken || guestSubmitting)return;
  const f=new FormData(publicForm);
  const date=value=>value?new Date(value).toISOString():null;
  const details={link:f.get("company"),customer:f.get("customer").trim(),phone:guestPhone(f.get("phone")),pickup:f.get("pickup").trim(),destination:f.get("destination").trim(),pickup_at:date(f.get("pickupAt")),arrive_by:date(f.get("arriveBy")),passengers:Number(f.get("passengers")),notes:f.get("notes").trim(),call_consent:f.has("callConsent")};
  if(!/^\+[1-9]\d{7,14}$/.test(details.phone)){guestStatus("Enter a valid phone number with country code.");return;}
  const fingerprint=JSON.stringify(details);
  if(guestAttempt?.fingerprint!==fingerprint)guestAttempt={fingerprint,id:crypto.randomUUID()};
  guestSubmitting = true;
  setCaptchaToken(captchaToken);
  try {
    const config=projectSettings();
    const response=await fetch(config.url+"/functions/v1/public-booking",{method:"POST",headers:{apikey:config.key,"Content-Type":"application/json"},body:JSON.stringify({...details,submission:guestAttempt.id,captcha:captchaToken}),signal:AbortSignal.timeout(15000)});
    const result=await response.json();
    if(!response.ok)throw new Error(result.error||"Booking unavailable.");
    publicForm.reset();guestAttempt=null;
    guestStatus("Request received. Reference: "+result.booking_id+". This is not yet a confirmed ride.");
  } catch(error){guestStatus(error.message);}
  finally{guestSubmitting = false; retryGuestCaptcha();}
});
loadGuestCompanies();


let selectedRequest = null;
let editingDispatchBooking = null;
const reviewForm=el("public-review-form");
const rpc=(name,body={})=>authorized("/rest/v1/rpc/"+name,{method:"POST",body});
const statusAdmin=value=>{el("public-admin-status").textContent=value;};
async function refreshPublicRequests(config) {
  if(account?.role!=="dispatcher"||!config)return;
  try {
    const requests=await authorized("/rest/v1/dispatch_ride_requests?select=*&state=eq.pending&order=created_at.desc&limit=50");
    if(project!==config)return;
    el("public-requests").replaceChildren(...requests.map(ride=>{
      const li=node("li","");
      li.append(node("span","",ride.customer+" | "+ride.pickup+" | "+(ride.pickup_at?new Date(ride.pickup_at).toLocaleString():"ASAP")+" | "+ride.verification_status));
      const button=node("button","button secondary","Review");
      button.addEventListener("click",()=>openPublicReview(ride));
      li.append(button);
      return li;
    }));
  } catch {if(project===config)statusAdmin("Online requests unavailable. Check Supabase migrations.");}
}
function openPublicReview(ride) {
  selectedRequest=ride;
  reviewForm.reset();
  for(const name of ["customer","phone","pickup","destination"])reviewForm.elements[name].value=ride[name];
  reviewForm.elements.time.value=ride.pickup_at?localDateTime(ride.pickup_at):"";
  reviewForm.elements.latitude.value=ride.pickup_lat??"";
  reviewForm.elements.longitude.value=ride.pickup_lon??"";
  reviewForm.elements.driver.replaceChildren(new Option("Choose a driver",""),...roster.map(d=>new Option(d.name,d.id)));
  el("review-details").textContent="Passengers: "+ride.passengers+" | "+(ride.arrive_by?"Arrive by "+new Date(ride.arrive_by).toLocaleString()+" | ":"")+(ride.notes||"No special instructions")+" | Verification: "+ride.verification_status;
  el("review-status").textContent="";
  el("public-review-dialog").showModal();
}
async function reviewAction(action) {
  if(!selectedRequest||!reviewForm.reportValidity())return;
  const r=selectedRequest, config=project;
  const buttons=[...reviewForm.querySelectorAll("button")];buttons.forEach(b=>b.disabled=true);
  try {
    const f=reviewForm.elements;
    const fields={p_id:r.id,p_revision:r.revision};
    const edited={p_customer:f.customer.value.trim(),p_phone:guestPhone(f.phone.value),p_pickup:f.pickup.value.trim(),p_destination:f.destination.value.trim(),p_pickup_at:f.time.value?new Date(f.time.value).toISOString():null};
    if(action==="save"){
      await rpc("edit_dispatch_ride_request",{...fields,...edited});
    }else if(action==="cancel"){
      if(!confirm("Cancel this request?"))return;
      await rpc("cancel_dispatch_ride_request",fields);
    }else{
      const dirty=edited.p_customer!==r.customer||edited.p_phone!==r.phone||edited.p_pickup!==r.pickup||edited.p_destination!==r.destination|| (edited.p_pickup_at?Date.parse(edited.p_pickup_at):null)!==(r.pickup_at?Date.parse(r.pickup_at):null);
      if(dirty)throw new Error("Save your changes before dispatching.");
      if(!confirm("Confirm this customer has verified the ride?"))return;
      if(action==="auto"){
        if(!f.latitude.value||!f.longitude.value||!f.trip.value)throw new Error("Enter verified coordinates and a trip duration.");
        const driver=await rpc("review_and_auto_assign",{...fields,p_lat:Number(f.latitude.value),p_lon:Number(f.longitude.value),p_trip_minutes:Number(f.trip.value)});
        if(!driver)statusAdmin("Confirmed; no eligible driver. Review the pending request to assign manually.");
        else statusAdmin("Confirmed and assigned to the best eligible driver.");
      }else{
        if(!f.driver.value||!f.drive.value)throw new Error("Choose a driver and pickup travel time.");
        await rpc("dispatch_reviewed_ride_request",{...fields,p_driver_id:f.driver.value,p_drive_minutes:Number(f.drive.value)});
      }
    }
    if(project===config){el("public-review-dialog").close();await refreshPublicRequests(config);refreshBookings(config);}
  }catch(error){el("review-status").textContent=error.message;}
  finally{buttons.forEach(b=>b.disabled=false);}
}
for(const [id,action] of [["save-public-request","save"],["cancel-public-request","cancel"],["auto-public-request","auto"],["dispatch-public-request","manual"]])el(id).addEventListener("click",()=>reviewAction(action));
for(const enabled of [true,false]) el(enabled?"enable-public-bookings":"disable-public-bookings").addEventListener("click",async()=>{
  try {
    const link=await rpc("set_dispatch_public_booking",{p_enabled:enabled});
    el("public-link-label").hidden=!link;el("public-link").value="";
    if(link){const url=new URL(location.href);url.hash="";url.search="";url.searchParams.set("company",link);el("public-link").value=url.toString();}
    statusAdmin(enabled?"Online bookings enabled. Share your link.":"Online booking link disabled.");
  }catch(error){statusAdmin(error.message);}
});
async function refreshAiKeys() {
  const keys=await rpc("list_dispatch_ai_keys");
  el("ai-key-list").replaceChildren(...keys.map(k=>{
    const li=node("li","");li.append(node("span","",k.label+(k.revoked_at?" (revoked)":"")));
    if(!k.revoked_at){const button=node("button","button danger","Revoke");button.type="button";button.onclick=async()=>{if(!confirm("Revoke this AI key?"))return;try{await rpc("revoke_dispatch_ai_key",{p_id:k.id});await refreshAiKeys();}catch(e){el("ai-keys-status").textContent=e.message;}};li.append(button);}
    return li;
  }));
}
function showAiSecret(secret){el("ai-secret").value=secret||"";el("ai-secret-label").hidden=!secret;}
el("manage-ai-keys").onclick=async()=>{showAiSecret(null);el("ai-keys-dialog").showModal();try{await refreshAiKeys();}catch(e){el("ai-keys-status").textContent=e.message;}};
el("ai-keys-dialog").addEventListener("close",()=>showAiSecret(null));
el("ai-keys-form").onsubmit=async e=>{e.preventDefault();try{const label=e.target.elements.label.value.trim();if(!label)throw new Error("Enter a label.");showAiSecret(await rpc("create_dispatch_ai_key",{p_label:label}));await refreshAiKeys();}catch(error){el("ai-keys-status").textContent=error.message;}};
for(const enabled of [true,false])el(enabled?"rotate-verifier":"revoke-verifier").onclick=async()=>{if(!confirm(enabled?"Replace the current verifier credential?":"Revoke the verifier credential?"))return;try{showAiSecret(await rpc("rotate_dispatch_verifier",{p_enabled:enabled}));el("ai-keys-status").textContent=enabled?"Store the verifier key securely.":"Verifier disabled.";}catch(e){el("ai-keys-status").textContent=e.message;}};

function openExistingBooking(booking) {
  editingDispatchBooking=booking;
  bookingForm.reset();
  bookingForm.querySelector("h2").textContent="Edit pickup booking";
  bookingForm.querySelector('button[type="submit"]').textContent="Save booking";
  const f=bookingForm.elements;
  f.driver.replaceChildren(new Option("Choose driver",""),...roster.map(d=>new Option(d.name,d.id)));
  f.driver.value=booking.driver_id;
  for(const name of ["customer","phone","pickup","destination"])f[name].value=booking[name]??"";
  f.time.value=localDateTime(booking.pickup_at);f.arriveBy.value=booking.arrive_by?localDateTime(booking.arrive_by):"";f.drive.value=booking.drive_minutes;
  message(el("booking-error"),"");el("booking-dialog").showModal();
}
el("booking-dialog").addEventListener("close",()=>{if(editingDispatchBooking) bookingForm.reset();editingDispatchBooking=null;bookingForm.querySelector("h2").textContent="Send pickup booking";bookingForm.querySelector('button[type="submit"]').textContent="Send booking";});
