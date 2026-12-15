const el = (id) => document.getElementById(id);
const lifeMs = 90000;
const labels = { available: "Available", on_hire: "On hire", offline: "Offline" };
const markerColors = { available: "#3cdbac", on_hire: "#ffc66e" };
const connection = el("login");
let project = null;
let session = null;
let renewal = null;
let timer = null;
let refreshing = false;
let roster = [];
let removing = null;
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

function projectSettings(form) {
  const url = new URL(String(form.get("url")).trim());
  const key = String(form.get("key")).trim();
  if (url.protocol !== "https:" || !/^[a-z0-9-]+\.supabase\.co$/.test(url.hostname)
      || url.username || url.password || url.port || url.pathname !== "/" || url.search || url.hash) {
    throw new Error("Enter the HTTPS URL of your hosted Supabase project.");
  }
  if (!/^sb_publishable_[A-Za-z0-9_-]+$/.test(key)) {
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

connection.addEventListener("submit", async (event) => {
  event.preventDefault();
  const button = event.submitter;
  button.disabled = true;
  message(el("login-error"), "");
  try {
    const form = new FormData(connection);
    const config = projectSettings(form);
    const auth = await request(config, "/auth/v1/token?grant_type=password", {
      method: "POST", body: { email: form.get("email").trim(), password: form.get("password") },
    });
    session = readSession(auth);
    project = config;
    connection.elements.password.value = "";
    try { localStorage.setItem("taximeter-dispatch-project", JSON.stringify(config)); } catch { /* Optional convenience. */ }
    el("connect").hidden = true;
    el("dashboard").hidden = false;
    el("sign-out").hidden = false;
    el("sync").textContent = "Loading driver locations…";
    initializeMap();
    refresh();
  } catch (error) {
    message(el("login-error"), error.message);
  } finally {
    button.disabled = false;
  }
});

try {
  const saved = JSON.parse(localStorage.getItem("taximeter-dispatch-project"));
  if (saved) {
    connection.elements.url.value = saved.url;
    connection.elements.key.value = saved.key;
  }
} catch { /* A connection can still be entered manually. */ }

function signOut(reason = "") {
  if (timer) clearTimeout(timer);
  session = null;
  renewal = null;
  project = null;
  roster = [];
  bookingAttempt = null;
  bookingForm.reset();
  el("booking-deliveries").replaceChildren();
  removing = null;
  firstFit = true;
  el("filter").value = "";
  render();
  for (const dialog of document.querySelectorAll("dialog[open]")) dialog.close();
  el("dashboard").hidden = true;
  el("sign-out").hidden = true;
  el("connect").hidden = false;
  message(el("login-error"), reason);
}

el("sign-out").addEventListener("click", () => {
  const config = project;
  const token = session?.token;
  signOut();
  if (config && token) request(config, "/auth/v1/logout?scope=local", { token, method: "POST" }).catch(() => {});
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
  try {
    const rows = await authorized("/rest/v1/dispatch_bookings?select=driver_id,pickup_at,arrive_by,created_at,delivered_at&order=created_at.desc&limit=10");
    if (project !== config) return;
    el("booking-deliveries").replaceChildren(...rows.map((booking) => {
      const driver = roster.find((entry) => entry.id === booking.driver_id);
      const time = new Date(booking.pickup_at).toLocaleString();
      const arrival = booking.arrive_by ? ` · Arrive by ${new Date(booking.arrive_by).toLocaleString()}` : "";
      return node("li", "", `${driver?.name ?? "Driver"} · ${time}${arrival} · ${booking.delivered_at ? "Delivered to phone" : "Waiting for driver"}`);
    }));
    message(el("booking-status"), rows.length ? "" : "No bookings sent yet.");
  } catch {
    if (project === config) message(el("booking-status"), "Booking status is unavailable. Check the dispatch database setup and connection.");
  }
}

el("new-booking").addEventListener("click", () => {
  const driver = bookingForm.elements.driver;
  const selected = driver.value;
  driver.replaceChildren(new Option("Choose a driver", ""), ...roster.map((entry) => new Option(entry.name, entry.id)));
  if (roster.some((entry) => entry.id === selected)) driver.value = selected;
  message(el("booking-error"), roster.length ? "" : "Add a driver before sending a booking.");
  el("booking-dialog").showModal();
});

bookingForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  const config = project;
  const data = new FormData(bookingForm);
  const date = new Date(data.get("time"));
  const customer = data.get("customer").trim();
  const pickup = data.get("pickup").trim();
  const destination = data.get("destination").trim();
  const arriveBy = data.get("arriveBy") ? new Date(data.get("arriveBy")) : null;
  if (!customer || !pickup || !Number.isFinite(date.getTime()) || date <= new Date()) {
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
    await authorized("/rest/v1/rpc/send_dispatch_booking", { method: "POST", body: { p_id: bookingAttempt.id, ...fields } });
    if (project !== config) return;
    bookingAttempt = null;
    bookingForm.reset();
    el("booking-dialog").close();
    refreshBookings(config);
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
el("add-driver").addEventListener("click", () => {
  el("pair-form").reset();
  el("pair-code").value = "";
  el("pair-form").hidden = false;
  el("pair-result").hidden = true;
  el("copy").textContent = "Copy code";
  message(el("pair-error"), "");
  el("pair-dialog").showModal();
});

el("pair-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const button = event.submitter;
  button.disabled = true;
  message(el("pair-error"), "");
  try {
    const form = new FormData(event.currentTarget);
    const name = form.get("name").trim();
    if (!name) throw new Error("Enter a driver name.");
    const token = [...crypto.getRandomValues(new Uint8Array(32))].map((part) => part.toString(16).padStart(2, "0")).join("");
    await authorized("/rest/v1/rpc/provision_dispatch_driver", { method: "POST", body: {
      p_name: name, p_vehicle: form.get("vehicle").trim(), p_token: token,
    } });
    el("pair-code").value = JSON.stringify({ url: project.url, key: project.key, token });
    el("pair-form").hidden = true;
    el("pair-result").hidden = false;
    el("pair-code").focus();
    refresh();
  } catch (error) {
    message(el("pair-error"), error.message);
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
