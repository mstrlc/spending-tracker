#!/usr/bin/env node
// Fills a running API with a made-up household for demos and screenshots: Alice (freelance designer) and Bob
// (employee), a Prague couple, with a year of ledger and the last two weeks waiting as bank rows in the Inbox.
// Everything goes through the public API, so the data obeys the same rules as anything typed in.
//
//   scripts/dev.sh demo [--today YYYY-MM-DD] [--seed N] [--email-prefix demo]
//
// Logins: <prefix>.alice@example.com and <prefix>.bob@example.com, password "demo-password". Every name, IBAN and
// amount here is invented; the same seed and today always give the same household.

const args = Object.fromEntries(
  process.argv.slice(2).reduce((pairs, arg, i, all) => (arg.startsWith("--") ? [...pairs, [arg.slice(2), all[i + 1]]] : pairs), []),
);
const API = (process.env.API_URL ?? "http://localhost:8080") + "/api";
const TODAY = args.today ?? new Date().toISOString().slice(0, 10);
const PREFIX = args["email-prefix"] ?? "demo";
const PASSWORD = "demo-password";

// ---- helpers -------------------------------------------------------------------------------------------------

let seed = Number(args.seed ?? 2026);
function rand() {
  // mulberry32
  seed = (seed + 0x6d2b79f5) | 0;
  let t = seed;
  t = Math.imul(t ^ (t >>> 15), t | 1);
  t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
}
const between = (lo, hi) => lo + rand() * (hi - lo);
const int = (lo, hi) => Math.floor(between(lo, hi + 1));
const chance = (p) => rand() < p;
const pick = (list) => list[Math.floor(rand() * list.length)];
/** A price as shops write them: whole crowns, often ending in 9 or 0. */
const price = (lo, hi) => {
  const v = Math.round(between(lo, hi));
  return chance(0.4) ? v - (v % 10) + 9 : v;
};
const groceryTotal = (lo, hi) => Math.round(between(lo, hi) * 10) / 10;

const day = (iso) => new Date(iso + "T00:00:00Z");
const iso = (d) => d.toISOString().slice(0, 10);
const addDays = (s, n) => iso(new Date(day(s).getTime() + n * 86400000));
const ym = (s) => s.slice(0, 7);
const dateIn = (month, d) => {
  const [y, m] = month.split("-").map(Number);
  const last = new Date(Date.UTC(y, m, 0)).getUTCDate();
  return `${month}-${String(Math.min(d, last)).padStart(2, "0")}`;
};
const nextMonth = (month) => {
  const [y, m] = month.split("-").map(Number);
  return m === 12 ? `${y + 1}-01` : `${y}-${String(m + 1).padStart(2, "0")}`;
};
const weekday = (s) => day(s).getUTCDay(); // 0 = Sunday
const minor = (crowns) => Math.round(crowns * 100);

function mod97(text) {
  let rest = 0;
  for (const c of text) {
    const v = /\d/.test(c) ? Number(c) : c.charCodeAt(0) - 55;
    rest = (v >= 10 ? rest * 100 + v : rest * 10 + v) % 97;
  }
  return rest;
}
const iban = (country, bban) => `${country}${String(98 - mod97(bban + country + "00")).padStart(2, "0")}${bban}`;
const czIban = (bank, prefix, number) => iban("CZ", bank + prefix.padStart(6, "0") + number.padStart(10, "0"));

let token = null;
async function api(method, path, body, as = token) {
  const res = await fetch(API + path, {
    method,
    headers: { "content-type": "application/json", ...(as ? { authorization: `Bearer ${as}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}\n${JSON.stringify(body)}`);
  return text ? JSON.parse(text) : null;
}

// ---- the calendar ----------------------------------------------------------------------------------------------

const START_MONTH = (() => {
  const [y, m] = TODAY.split("-").map(Number);
  return m === 12 ? `${y}-01` : `${y - 1}-${String(m + 1).padStart(2, "0")}`;
})();
const START = `${START_MONTH}-01`;
const YESTERDAY = addDays(TODAY, -1);
/** Rows after this on the bank-fed accounts wait in the Inbox instead of being filed. */
const CUTOFF = addDays(TODAY, -15);
const months = [];
for (let m = START_MONTH; `${m}-01` <= TODAY; m = nextMonth(m)) months.push(m);
const monthNum = (month) => Number(month.slice(5));

// ---- setup -----------------------------------------------------------------------------------------------------

const aliceEmail = `${PREFIX}.alice@example.com`;
const bobEmail = `${PREFIX}.bob@example.com`;

async function signup(email, displayName) {
  try {
    await api("POST", "/auth/signup", { email, password: PASSWORD, displayName }, null);
  } catch (e) {
    if (String(e.message).includes("→ 409")) {
      throw new Error(`${email} already exists here. Run with --email-prefix <something else> to make another demo household.`);
    }
    throw e;
  }
  const { token: t, me } = await api("POST", "/auth/token", { email, password: PASSWORD }, null);
  return { token: t, id: me.id };
}

console.log(`Demo household on ${API}, ${START} → ${YESTERDAY} (Inbox from ${addDays(CUTOFF, 1)})`);
const alice = await signup(aliceEmail, "Alice");
const bob = await signup(bobEmail, "Bob");
token = alice.token;

const household = await api("POST", "/households", { name: "Alice & Bob (demo)", currency: "CZK" });
const H = `/households/${household.id}`;
const invite = await api("POST", `${H}/invites`, { email: bobEmail, role: "member" });
await api("POST", `/invites/${invite.token}/accept`, undefined, bob.token);
await api("PUT", `${H}/settings`, { autoMatch: true, debtsFrom: START, jointFunding: "pot" });

const ALICE = alice.id;
const BOB = bob.id;

// Accounts. Joint and Alice's are read from the bank (statements of the last two weeks); the rest are ledger only.
const IBAN = {
  joint: czIban("0300", "", "2178493610"),
  alice: iban("LT", "32500" + "41728396514"),
  bob: czIban("0100", "35", "8829104417"),
  savings: czIban("5500", "", "6610284735"),
  family: czIban("0800", "", "1938475012"),
  landlord: czIban("2010", "", "2400918273"),
  studio: czIban("0100", "", "7701294836"),
  mapleway: czIban("0300", "", "2650018374"),
  nordwind: czIban("2700", "", "1290837465"),
  cssz: czIban("0710", "", "38001"),
  vzp: czIban("0710", "", "1114001"),
  energy: czIban("0300", "", "717171"),
  o2: czIban("0300", "", "100100"),
  stavebko: czIban("0300", "", "800290"),
};
const account = async (input) => (await api("POST", `${H}/accounts`, input)).id;
const A = {
  joint: await account({ name: "Joint account", kind: "bank", iban: IBAN.joint }),
  alice: await account({ name: "Alice – Revolut", kind: "bank", ownerUserId: ALICE, iban: IBAN.alice }),
  bob: await account({ name: "Bob – KB", kind: "bank", ownerUserId: BOB, iban: IBAN.bob }),
  card: await account({ name: "Bob – credit card", kind: "credit_card", ownerUserId: BOB, cards: ["4917"] }),
  savings: await account({ name: "Savings", kind: "savings", iban: IBAN.savings, interestTaxPercent: 15 }),
  cash: await account({ name: "Cash", kind: "cash" }),
};

// Categories: the starter set plus subcategories.
const cats = await api("GET", `${H}/categories`);
const C = Object.fromEntries((Array.isArray(cats) ? cats : cats.categories).map((c) => [c.name, c.id]));
const sub = async (parent, name) => (C[name] = (await api("POST", `${H}/categories`, { name, parentId: C[parent] })).id);
for (const [parent, names] of Object.entries({
  Housing: ["Rent", "Energy", "Internet & phone", "Home & furniture"],
  Groceries: ["Coffee"],
  Transport: ["Fuel", "Public transport", "Car service", "Taxi"],
  Health: ["Pharmacy", "Doctors"],
  Shopping: ["Clothes", "Electronics", "Drugstore"],
  Leisure: ["Sports", "Culture", "Books"],
})) {
  for (const name of names) await sub(parent, name);
}

// Who earns more pays more: 55/45 by default, groceries down the middle.
await api("POST", `${H}/split-rules`, { validFrom: START, shares: [{ userId: BOB, weight: 55 }, { userId: ALICE, weight: 45 }] });
await api("POST", `${H}/split-rules`, { validFrom: START, categoryId: C.Groceries, shares: [{ userId: BOB, weight: 1 }, { userId: ALICE, weight: 1 }] });

const trip = async (name, startDate, endDate, notes = "") => (await api("POST", `${H}/trips`, { name, startDate, endDate, notes })).id;
const T = {};

// ---- the year, as events ---------------------------------------------------------------------------------------

/** Every event, posted in date order once generated. */
const events = [];
const ev = (date, kind, data) => {
  if (date >= START && date <= YESTERDAY) events.push({ date, kind, ...data });
};
/** whose: ALICE, BOB or null (joint). */
const spend = (date, crowns, merchant, category, acc, whose, extra = {}) =>
  ev(date, "expense", { crowns, merchant, category, acc, whose, ...extra });
const transfer = (date, crowns, from, to, notes = "") => ev(date, "transfer", { crowns, from, to, notes });

const fx = () => Math.round(between(24.2, 25.4) * 100) / 100;
/** A euro payment: booked in crowns at the day's rate, remembering the euros. */
const euro = (date, eur, merchant, category, acc, whose, extra = {}) => {
  const rate = fx();
  spend(date, Math.round(eur * rate), merchant, category, acc, whose, { origMinor: minor(eur), origCurrency: "EUR", ...extra });
};

const isChristmas = (m) => monthNum(m) === 12;
let netflixPrice = 329;

for (const month of months) {
  const first = `${month}-01`;
  const mm = monthNum(month);

  // Housing, from the joint account.
  spend(dateIn(month, 1), 21500, "Rent – Korunní 18", "Rent", "joint", null);
  spend(dateIn(month, 15), mm >= 10 || mm <= 3 ? 2650 : 1850, "Pražská energetika", "Energy", "joint", null, { notes: "Monthly advance" });
  spend(dateIn(month, 20), 699, "O2", "Internet & phone", "joint", null, { notes: "Home internet" });
  spend(dateIn(month, 22), 449, "Vodafone", "Internet & phone", "alice", ALICE);
  spend(dateIn(month, 22), 549, "Vodafone", "Internet & phone", "bob", BOB);

  // Subscriptions: Netflix is joint but on Alice's card, so Bob owes his share; it went up in September.
  if (month >= "2026-09") netflixPrice = 359;
  spend(dateIn(month, 14), netflixPrice, "Netflix", "Subscriptions", "alice", null);
  spend(dateIn(month, 3), 269, "Spotify", "Subscriptions", "bob", null, { notes: "Duo" });
  spend(dateIn(month, 9), 79, "Apple iCloud+", "Subscriptions", "alice", ALICE);
  spend(dateIn(month, 1), 1190, "Form Factory", "Sports", "bob", BOB, { notes: "Gym membership" });
  if (mm === 1) spend(dateIn(month, 6), 3650, "Lítačka", "Public transport", "alice", ALICE, { notes: "Annual pass" });
  if (mm === 3) spend(dateIn(month, 4), 1490, "Adobe", "Subscriptions", "alice", ALICE, { notes: "Creative Cloud, yearly" });

  // Money moves on the 1st–3rd: top-ups of the joint account, savings, the credit card bill.
  transfer(dateIn(month, 2), 19000, "bob", "joint", "Joint top-up");
  transfer(dateIn(month, 2), 16000, "alice", "joint", "Joint top-up");
  transfer(dateIn(month, 3), 12000, "bob", "savings", "Savings");
  transfer(dateIn(month, 4), 8000, "alice", "savings", "Savings");
  ev(dateIn(month, 18), "cardBill", {});
  if (chance(0.35)) transfer(dateIn(month, int(5, 25)), pick([1000, 1000, 2000]), "alice", "cash", "ATM");

  // Investing: Bob's ETF on the 5th, Alice's ETF and pension, building savings from joint.
  ev(dateIn(month, 5), "contribution", { asset: "etfBob", crowns: 5000, acc: "bob" });
  ev(dateIn(month, 6), "contribution", { asset: "etfAlice", crowns: 2500, acc: "alice" });
  ev(dateIn(month, 10), "contribution", { asset: "pension", crowns: 1000, acc: "alice" });
  ev(dateIn(month, 20), "contribution", { asset: "stavebko", crowns: 1700, acc: "joint" });

  // Income. Bob's payslip for the month before arrives on the 12th.
  ev(dateIn(month, 12), "salary", { earned: (() => { const [y, m] = month.split("-").map(Number); return m === 1 ? `${y - 1}-12` : `${y}-${String(m - 1).padStart(2, "0")}`; })() });
  // Alice invoices two clients, paid mid-month; her social and health advances go out on the 20th.
  ev(dateIn(month, int(13, 17)), "invoice", { payer: "Studio Brnoform s.r.o.", crowns: pick([38000, 42000, 42000, 46500, 51000]) });
  if (chance(0.65)) ev(dateIn(month, int(18, 27)), "invoice", { payer: "Mapleway a.s.", crowns: pick([12000, 18500, 24000, 31000]) });
  ev(dateIn(month, 20), "deduction", { source: "ČSSZ – social insurance advance", crowns: 5720 });
  ev(dateIn(month, 20), "deduction", { source: "VZP – health insurance advance", crowns: 3143 });
  ev(dateIn(month, 28), "interest", {});
  if (isChristmas(month)) ev(dateIn(month, 20), "gift", { from: "Grandma Věra", crowns: 5000, to: ALICE });
  if (chance(0.35)) ev(dateIn(month, int(1, 28)), "vinted", { crowns: price(180, 900) });

  // Every day.
  for (let d = 1; d <= 31; d++) {
    const date = dateIn(month, d);
    if (date.slice(8) !== String(d).padStart(2, "0")) break;
    const wd = weekday(date);
    const workday = wd >= 1 && wd <= 5;

    // The big shop: Saturday Rohlík delivery or Kaufland/Lidl, from the joint account.
    if (wd === 6) {
      if (chance(0.55)) spend(date, groceryTotal(1400, 2900), "Rohlík.cz", "Groceries", "joint", null);
      else spend(date, groceryTotal(900, 2300), pick(["Kaufland", "Lidl", "Lidl"]), "Groceries", "joint", null);
    }
    // Top-ups on the way home, from whoever's card: joint food, so the other owes half.
    if (workday && chance(0.35)) spend(date, groceryTotal(89, 620), pick(["Albert", "Billa", "Albert", "Tesco Expres"]), "Groceries", chance(0.5) ? "alice" : "bob", null);
    if (chance(0.06)) spend(date, price(45, 140), pick(["Pekárna Kabát", "Farmers' market Jiřák"]), "Groceries", "cash", null);

    // Lunches: Bob in the canteen, Alice in bistros near the studio.
    if (workday && chance(0.75)) spend(date, price(119, 165), "Nordwind canteen", "Eating out", "bob", BOB);
    if (workday && chance(0.4)) spend(date, price(169, 289), pick(["Bistro Proti proudu", "Lokál Dlouhááá", "Kantýna", "Mamacoffee"]), "Eating out", "alice", ALICE);
    if (chance(0.09)) spend(date, price(75, 145), pick(["Mamacoffee", "Café Lajka", "Starbucks"]), "Eating out", pick(["alice", "alice", "bob"]), chance(0.5) ? ALICE : BOB);

    // Dinners out and delivery, joint, from either.
    if ((wd === 5 || wd === 6) && chance(0.3)) spend(date, price(780, 2400), pick(["Lokál Dlouhááá", "Café Savoy", "Pizza Nuova", "Sansho", "Las Adelitas"]), "Eating out", pick(["alice", "bob"]), null);
    if (chance(0.07)) spend(date, price(340, 790), pick(["Wolt", "Foodora"]), "Eating out", pick(["alice", "bob"]), null);

    // Getting around.
    if (chance(0.035)) spend(date, price(140, 420), "Bolt", "Taxi", pick(["alice", "bob"]), chance(0.6) ? null : ALICE);
  }

  // Bob fills the (joint) car on his credit card twice a month.
  spend(dateIn(month, int(3, 12)), price(1350, 1950), pick(["Shell", "OMV", "MOL"]), "Fuel", "card", null);
  spend(dateIn(month, int(16, 27)), price(1350, 1950), pick(["Shell", "OMV", "MOL"]), "Fuel", "card", null);
  if (chance(0.5)) spend(dateIn(month, int(1, 28)), price(40, 160), "Parkování Praha", "Transport", "card", null);

  // Drugstore and pharmacy.
  spend(dateIn(month, int(1, 28)), price(280, 940), pick(["dm drogerie", "Rossmann"]), "Drugstore", "joint", null);
  if (chance(0.45)) spend(dateIn(month, int(1, 28)), price(129, 520), pick(["Dr.Max", "Benu"]), "Pharmacy", pick(["alice", "bob"]), chance(0.5) ? ALICE : BOB);
  spend(dateIn(month, int(1, 28)), 489, "Doubleshot", "Coffee", "joint", null, { notes: "Beans, 2 × 250 g" });

  // Leisure.
  if (chance(0.5)) spend(dateIn(month, int(1, 28)), 2 * price(219, 289), pick(["Cinema City", "Kino Lucerna", "Bio Oko"]), "Culture", pick(["alice", "bob"]), null);
  if (chance(0.4)) spend(dateIn(month, int(1, 28)), price(299, 549), "Knihy Dobrovský", "Books", "alice", ALICE);
  if (chance(0.25)) spend(dateIn(month, int(1, 28)), price(390, 1290), "GoOut", "Culture", pick(["alice", "bob"]), null, { notes: "Concert tickets" });
  if (chance(0.3)) spend(dateIn(month, int(1, 28)), price(150, 300), "Climbing gym Smíchoff", "Sports", "bob", BOB);

  // Clothes.
  if (chance(0.5)) spend(dateIn(month, int(1, 28)), price(590, 2490), pick(["Zara", "H&M", "COS", "Vinted"]), "Clothes", "alice", ALICE);
  if (chance(0.3)) spend(dateIn(month, int(1, 28)), price(690, 2990), pick(["Decathlon", "Zalando", "Uniqlo"]), "Clothes", "bob", BOB);
}

// One-offs through the year.
const at = (month, d) => {
  const m = months.find((x) => monthNum(x) === month);
  return m ? dateIn(m, d) : null;
};
const once = (date, ...rest) => date && spend(date, ...rest);

// Christmas: presents for both families, a tree, the work party.
once(at(12, 6), 3890, "Alza.cz", "Gifts", "bob", null, { notes: "Presents for Bob's parents" });
once(at(12, 10), 2460, "Knihy Dobrovský", "Gifts", "alice", null, { notes: "Books for everyone" });
once(at(12, 14), 1290, "Manufaktura", "Gifts", "alice", ALICE, { notes: "For her sister" });
once(at(12, 19), 899, "Vánoční stromky Hanák", "Home & furniture", "cash", null, { notes: "Christmas tree" });
once(at(12, 21), 4180, "Rohlík.cz", "Groceries", "joint", null, { notes: "Christmas shop" });
once(at(12, 23), 1650, "Tchibo", "Gifts", "bob", BOB, { notes: "For Alice" });
once(at(12, 23), 2390, "Lush", "Gifts", "alice", ALICE, { notes: "For Bob" });

// Winter: the motorway vignette, a dentist, a ski weekend.
once(at(1, 29), 2440, "eDálnice", "Transport", "card", null, { notes: "Annual vignette" });
once(at(2, 11), 1200, "Zubní ordinace Vinohrady", "Doctors", "alice", ALICE, { notes: "Check-up and cleaning" });

// IKEA and Alza with lines: one payment, things for both and for one.
const ikea = at(3, 14);
if (ikea) {
  spend(ikea, 8470, "IKEA", null, "bob", null, {
    lines: [
      { category: "Home & furniture", crowns: 5990, notes: "KALLAX shelf", whose: null },
      { category: "Home & furniture", crowns: 1490, notes: "Bedding", whose: null },
      { category: "Home & furniture", crowns: 990, notes: "Desk lamp for Alice's studio", whose: ALICE },
    ],
  });
}
const alza = at(5, 7);
if (alza) {
  spend(alza, 9188, "Alza.cz", null, "bob", null, {
    lines: [
      { category: "Electronics", crowns: 6990, notes: "Sony WH-1000XM5 (refurbished)", whose: BOB },
      { category: "Home & furniture", crowns: 2198, notes: "Electric kettle + toaster", whose: null },
    ],
  });
}
const zara = at(4, 11);
if (zara) {
  spend(zara, 3270, "Zara", "Clothes", "alice", ALICE, { key: "zara" });
  spend(addDays(zara, 9), -1290, "Zara", "Clothes", "alice", ALICE, { refundOf: "zara", notes: "Returned the jacket" });
}
once(at(4, 18), 7840, "Autoservis Hrubý", "Car service", "card", null, { notes: "Service + brake pads" });
once(at(4, 4), 900, "Pneuservis Strašnice", "Car service", "card", null, { notes: "Summer tyres on" });
once(at(11, 1), 900, "Pneuservis Strašnice", "Car service", "card", null, { notes: "Winter tyres on" });
once(at(6, 9), 5400, "Eiffel Optic", "Doctors", "bob", BOB, { notes: "New glasses" });
once(at(9, 3), 2380, "Decathlon", "Sports", "alice", ALICE, { notes: "Running shoes" });
once(at(9, 20), 1850, "Botanicus", "Gifts", "bob", null, { notes: "Wedding present for Tomáš & Eva" });
once(at(10, 10), 14990, "iStyle", "Electronics", "alice", ALICE, { notes: "iPad Air for work" });

// Trips. Vienna in February: train, hotel, euros everywhere.
const vienna = at(2, 13);
if (vienna) {
  T.vienna = await trip("Vienna weekend", vienna, addDays(vienna, 2), "Train there, Albertina, too much cake");
  const t = { trip: "vienna" };
  euro(addDays(vienna, -20), 78, "ÖBB", "Travel", "alice", null, { ...t, notes: "Train tickets for two" });
  euro(addDays(vienna, -18), 236, "Booking.com", "Travel", "bob", null, { ...t, notes: "Hotel Motto, 2 nights" });
  euro(vienna, 46.4, "Café Sperl", "Eating out", "bob", null, t);
  euro(addDays(vienna, 1), 39, "Albertina", "Culture", "alice", null, t);
  euro(addDays(vienna, 1), 88.9, "Plachutta", "Eating out", "bob", null, t);
  euro(addDays(vienna, 1), 21.8, "Demel", "Eating out", "alice", null, t);
  euro(addDays(vienna, 2), 17.5, "Billa", "Groceries", "alice", null, t);
}
// Istria in July: the apartment booked in March as one lump sum, then fuel, tolls and food in euros.
const istria = at(7, 18);
if (istria) {
  T.istria = await trip("Istria by car", istria, addDays(istria, 13), "Two weeks in Rovinj and around");
  const t = { trip: "istria" };
  once(at(3, 8), 32400, "Airbnb", "Travel", "alice", null, { ...t, notes: "Apartment in Rovinj, 13 nights" });
  once(at(6, 25), 1990, "Pojišťovna Kooperativa", "Travel", "bob", null, { ...t, notes: "Travel insurance for two" });
  euro(istria, 32.7, "ASFINAG", "Transport", "card", null, { ...t, notes: "Austrian vignette + tunnels" });
  euro(istria, 84.2, "OMV", "Fuel", "card", null, t);
  euro(addDays(istria, 1), 18.4, "HAC tolls", "Transport", "card", null, t);
  for (let i = 1; i <= 12; i++) {
    const d = addDays(istria, i);
    if (chance(0.7)) euro(d, Math.round(between(48, 115) * 10) / 10, pick(["Konoba Veli Jože", "Pizzeria Da Sergio", "Monte Mulini bar", "Bookeria", "Kantinon"]), "Eating out", pick(["alice", "bob"]), null, t);
    if (chance(0.6)) euro(d, Math.round(between(14, 46) * 10) / 10, pick(["Konzum", "Plodine", "Lidl"]), "Groceries", pick(["alice", "bob"]), null, t);
    if (chance(0.15)) euro(d, Math.round(between(12, 40)), pick(["Parking Valdibora", "Brijuni boat"]), "Travel", "bob", null, t);
  }
  euro(addDays(istria, 13), 79.6, "OMV", "Fuel", "card", null, t);
  euro(addDays(istria, 13), 18.4, "HAC tolls", "Transport", "card", null, t);
}

// Quarterly settle-ups between the two, by bank transfer.
for (const month of months) if ([3, 6, 9].includes(monthNum(month))) ev(dateIn(month, 28), "settle", {});

// ---- assets ----------------------------------------------------------------------------------------------------

const asset = async (input) => (await api("POST", `${H}/assets`, input)).id;
const AS = {
  etfBob: await asset({ name: "Bob – World ETF", kind: "fund", ownerUserId: BOB, notes: "Monthly buy through the broker" }),
  etfAlice: await asset({ name: "Alice – World ETF", kind: "fund", ownerUserId: ALICE }),
  pension: await asset({ name: "Alice – pension fund (DIP)", kind: "scheme", ownerUserId: ALICE }),
  stavebko: await asset({ name: "Building savings", kind: "scheme", notes: "Joint, six-year contract" }),
  car: await asset({ name: "Škoda Octavia Combi 2019", kind: "vehicle" }),
};
// What was there before this year: no account, before the ledger starts.
const contribution = (assetKey, body) => api("POST", `${H}/assets/${AS[assetKey]}/contributions`, body);
const valuation = (assetKey, date, crowns, notes = "") => api("POST", `${H}/assets/${AS[assetKey]}/valuations`, { date, valueMinor: minor(crowns), notes });
const before = addDays(START, -400);
await contribution("etfBob", { date: before, amountMinor: minor(148000), notes: "Holdings before the app" });
await contribution("etfAlice", { date: before, amountMinor: minor(61000), notes: "Holdings before the app" });
await contribution("pension", { date: before, amountMinor: minor(38500), notes: "Balance before the app" });
await contribution("stavebko", { date: before, amountMinor: minor(52000), notes: "Balance before the app" });
await contribution("car", { date: addDays(START, -700), amountMinor: minor(389000), notes: "Bought from a dealer, 61k km" });
await valuation("etfBob", addDays(START, -1), 171200);
await valuation("etfAlice", addDays(START, -1), 68900);
await valuation("pension", addDays(START, -1), 41100);
await valuation("stavebko", addDays(START, -1), 55800);
await valuation("car", addDays(START, -1), 342000, "Sauto listings for the same year and mileage");

// ---- posting ---------------------------------------------------------------------------------------------------

// Balances at the start, as a balance check on each account the bank doesn't report until later.
const opening = { joint: 31800, alice: 46200, bob: 58400, card: -6240, savings: 186500, cash: 2300 };
for (const [key, crowns] of Object.entries(opening)) {
  await api("POST", `${H}/accounts/${A[key]}/balances`, { date: addDays(START, -1), amountMinor: minor(crowns), notes: "Opening balance" });
}
const bal = { ...opening };
const feeds = { joint: [], alice: [] };
const fedAfterCutoff = (acc, date) => (acc === "joint" || acc === "alice") && date > CUTOFF;
const ids = {};
let cardSpent = -opening.card;
let rowNo = 0;
let etfIndex = 1;

/** A bank row for the Inbox, as GoCardless reports it. */
function row(acc, date, crowns, counterparty, { counterIban, message, code } = {}) {
  rowNo++;
  const out = crowns < 0;
  const amount = crowns.toFixed(2);
  const r = {
    transactionId: `demo-${acc}-${date}-${rowNo}`,
    bookingDate: date,
    valueDate: date,
    transactionAmount: { amount, currency: "CZK" },
  };
  if (acc === "alice") {
    r[out ? "creditorName" : "debtorName"] = counterparty;
    if (counterIban) r[out ? "creditorAccount" : "debtorAccount"] = { iban: counterIban };
    r.remittanceInformationUnstructured = message ?? (out ? `To ${counterparty}` : `Payment from ${counterparty}`);
    r.proprietaryBankTransactionCode = code ?? (counterIban ? "TRANSFER" : "CARD_PAYMENT");
  } else if (counterIban) {
    r[out ? "creditorName" : "debtorName"] = counterparty;
    r[out ? "creditorAccount" : "debtorAccount"] = { iban: counterIban };
    r.remittanceInformationUnstructured = message ?? "";
  } else {
    // ČSOB card payment: the real date and place ride in the message.
    const [y, m, d] = date.split("-");
    const amt = Math.abs(crowns).toFixed(2).replace(".", ",");
    r.bookingDate = addDays(date, 1) <= YESTERDAY ? addDays(date, 1) : date;
    r.remittanceInformationUnstructured = `Částka: ${amt} CZK ${d}.${m}.${y}Místo: ${counterparty.toUpperCase()}`;
  }
  feeds[acc].push(r);
}
const counterIban = { joint: IBAN.joint, alice: IBAN.alice, bob: IBAN.bob, savings: IBAN.savings };
const ownerOf = { alice: ALICE, bob: BOB };

async function post(e) {
  switch (e.kind) {
    case "expense": {
      if (fedAfterCutoff(e.acc, e.date)) {
        if (e.refundOf) return;
        return row(e.acc, e.date, -e.crowns, e.merchant);
      }
      const body = {
        date: e.date,
        amountMinor: minor(e.crowns),
        merchant: e.merchant,
        accountId: A[e.acc],
        paidByUserId: e.whose,
        notes: e.notes ?? "",
      };
      if (e.lines) body.lines = e.lines.map((l) => ({ categoryId: C[l.category], amountMinor: minor(l.crowns), notes: l.notes, paidByUserId: l.whose }));
      else body.categoryId = C[e.category];
      if (e.trip) body.tripId = T[e.trip];
      if (e.origCurrency) Object.assign(body, { originalAmountMinor: e.origMinor, originalCurrency: e.origCurrency });
      if (e.refundOf) body.refundOfId = ids[e.refundOf];
      const created = await api("POST", `${H}/expenses`, body);
      if (e.key) ids[e.key] = created.id;
      bal[e.acc] -= e.crowns;
      if (e.acc === "card") cardSpent += e.crowns;
      return;
    }
    case "transfer": {
      const fedFrom = fedAfterCutoff(e.from, e.date);
      const fedTo = fedAfterCutoff(e.to, e.date);
      if (fedFrom || fedTo) {
        if (fedFrom) row(e.from, e.date, -e.crowns, e.to === "cash" ? "ATM Praha Václavské nám." : "Own account", { counterIban: counterIban[e.to], message: e.notes, code: e.to === "cash" ? "ATM" : "TRANSFER" });
        if (fedTo) row(e.to, e.date, e.crowns, e.from === "bob" ? "Bob Novák" : e.from === "alice" ? "Alice Nováková" : "Own account", { counterIban: counterIban[e.from], message: e.notes, code: "TOPUP" });
        // The side that isn't read still moves in the ledger once the row is filed; leave both to the Inbox.
        return;
      }
      await api("POST", `${H}/transfers`, { date: e.date, amountMinor: minor(e.crowns), fromAccountId: A[e.from], toAccountId: A[e.to], notes: e.notes });
      bal[e.from] -= e.crowns;
      bal[e.to] += e.crowns;
      return;
    }
    case "cardBill": {
      if (cardSpent <= 0) return;
      const crowns = Math.round(cardSpent * 100) / 100;
      cardSpent = 0;
      return post({ kind: "transfer", date: e.date, crowns, from: "bob", to: "card", notes: "Credit card bill" });
    }
    case "contribution": {
      if (fedAfterCutoff(e.acc, e.date)) {
        const to = e.asset === "stavebko" ? ["ČSOB Stavební spořitelna", IBAN.stavebko, "Building savings"] : ["Broker", czIban("2010", "", "8800" + String(e.crowns)), "ETF buy"];
        return row(e.acc, e.date, -e.crowns, to[0], { counterIban: to[1], message: to[2], code: "TRANSFER" });
      }
      await contribution(e.asset, { date: e.date, amountMinor: minor(e.crowns), accountId: A[e.acc] });
      bal[e.acc] -= e.crowns;
      return;
    }
    case "salary": {
      const bonus = e.earned.endsWith("-11") ? 32000 : 0;
      const gross = 78000 + bonus;
      const social = Math.round(gross * 0.071);
      const health = Math.round(gross * 0.045);
      const tax = Math.round(gross * 0.15) - 2570;
      await api("POST", `${H}/income`, {
        date: e.date,
        amountMinor: minor(gross),
        source: "Nordwind Logistics s.r.o.",
        accountId: A.bob,
        recipientUserId: BOB,
        earnedMonth: e.earned,
        categoryId: C.Salary,
        notes: bonus ? "Includes the year-end bonus" : "",
        deductions: [
          { source: "Income tax", amountMinor: minor(tax) },
          { source: "Social insurance", amountMinor: minor(social) },
          { source: "Health insurance", amountMinor: minor(health) },
        ],
      });
      bal.bob += gross - social - health - tax;
      return;
    }
    case "invoice": {
      if (fedAfterCutoff("alice", e.date)) {
        return row("alice", e.date, e.crowns, e.payer, { counterIban: e.payer.startsWith("Studio") ? IBAN.studio : IBAN.mapleway, message: `Faktura ${e.date.slice(0, 4)}${String(rowNo).padStart(3, "0")}`, code: "TRANSFER" });
      }
      await api("POST", `${H}/income`, { date: e.date, amountMinor: minor(e.crowns), source: e.payer, accountId: A.alice, recipientUserId: ALICE, categoryId: C.Business });
      bal.alice += e.crowns;
      return;
    }
    case "deduction": {
      if (fedAfterCutoff("alice", e.date)) {
        return row("alice", e.date, -e.crowns, e.source.split(" – ")[0], { counterIban: e.source.startsWith("ČSSZ") ? IBAN.cssz : IBAN.vzp, message: "Záloha", code: "TRANSFER" });
      }
      await api("POST", `${H}/income`, { date: e.date, amountMinor: minor(e.crowns), source: e.source, accountId: A.alice, recipientUserId: ALICE, kind: "deduction" });
      bal.alice -= e.crowns;
      return;
    }
    case "interest": {
      const gross = Math.round(bal.savings * 0.032 / 12);
      const tax = Math.round(gross * 0.15);
      await api("POST", `${H}/income`, {
        date: e.date,
        amountMinor: minor(gross),
        source: "Interest",
        accountId: A.savings,
        categoryId: C["Bank bonuses & interest"],
        deductions: [{ source: "Tax on interest", amountMinor: minor(tax) }],
      });
      bal.savings += gross - tax;
      // The ETFs drift up, with the odd bad month; valued at each month's end.
      etfIndex *= 1 + between(-0.035, 0.045);
      return;
    }
    case "gift": {
      await api("POST", `${H}/income`, { date: e.date, amountMinor: minor(e.crowns), source: e.from, accountId: A.alice, recipientUserId: e.to, categoryId: C["Family & gifts"], notes: "Christmas" });
      bal.alice += e.crowns;
      return;
    }
    case "vinted": {
      if (fedAfterCutoff("alice", e.date)) return row("alice", e.date, e.crowns, "Vinted", { message: "Vinted payout", code: "TRANSFER" });
      await api("POST", `${H}/income`, { date: e.date, amountMinor: minor(e.crowns), source: "Vinted", accountId: A.alice, recipientUserId: ALICE, categoryId: C["Side work"], notes: "Sold clothes" });
      bal.alice += e.crowns;
      return;
    }
    case "settle": {
      const { balances } = await api("GET", `${H}/balances`);
      const owed = balances.find((b) => b.amountMinor > 0);
      if (!owed) return;
      const crowns = Math.floor(owed.amountMinor / 100 / 500) * 500;
      if (crowns < 500) return;
      await api("POST", `${H}/settlements`, { date: e.date, fromUserId: owed.fromUserId, toUserId: owed.toUserId, amountMinor: minor(crowns), notes: "Quarterly settle-up" });
      return;
    }
  }
}

events.sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : 0));
let lastMonth = null;
let done = 0;
const etfStart = { etfBob: 171200, etfAlice: 68900 };
const etfPaid = { etfBob: 0, etfAlice: 0 };
for (const e of events) {
  const month = ym(e.date);
  if (lastMonth && month !== lastMonth) {
    // Month end: value the funds and the pension at what's gone in, times how the market did.
    const end = addDays(`${month}-01`, -1);
    for (const k of ["etfBob", "etfAlice"]) await valuation(k, end, Math.round((etfStart[k] + etfPaid[k]) * etfIndex / 100) * 100);
    process.stdout.write(`  ${lastMonth} done (${done} items)\n`);
  }
  lastMonth = month;
  if (e.kind === "contribution" && etfPaid[e.asset] !== undefined && !fedAfterCutoff(e.acc, e.date)) etfPaid[e.asset] += e.crowns / etfIndex;
  await post(e);
  done++;
}
console.log(`  ${lastMonth} done (${done} items)`);

// Statements for the slow assets.
await valuation("pension", YESTERDAY, 41100 + 12 * 1000 + 2900, "Statement from the pension company");
await valuation("stavebko", `${months.find((m) => monthNum(m) === 12) ?? months[0]}-31`, 55800 + 1700 + 1100, "Annual statement");
await valuation("car", `${months[Math.floor(months.length / 2)]}-15`, 318000);
await valuation("car", YESTERDAY, 296000, "Sauto listings, 101k km");

// ---- the Inbox: the last two weeks of the joint and Alice's account, as uploaded statements ------------------------

const feed = async (acc, name, institution, ibanValue) =>
  (await api("POST", `${H}/bank-feeds`, { accountId: A[acc], name, institution, iban: ibanValue, currency: "CZK", importFrom: addDays(CUTOFF, 1) })).id;
const F = {
  joint: await feed("joint", "ČSOB joint CZK", "csob", IBAN.joint),
  alice: await feed("alice", "Revolut CZK", "revolut", IBAN.alice),
};
for (const acc of ["joint", "alice"]) {
  const result = await api("POST", `${H}/bank-feeds/${F[acc]}/statements`, {
    content: JSON.stringify({ transactions: { booked: feeds[acc] } }),
    fileName: `${acc}-statement.json`,
  });
  console.log(`  Inbox: ${result.added} rows on ${acc}`);
}

// Rules the household has taught the Inbox so far.
const merchants = await api("GET", `${H}/merchants`);
const M = Object.fromEntries((Array.isArray(merchants) ? merchants : merchants.merchants).map((m) => [m.name, m.id]));
const rule = (input) => api("POST", `${H}/inbox-rules`, input);
await rule({ name: "Social insurance advance", counterpartyIban: IBAN.cssz, outcome: "deduction", incomeSource: "ČSSZ – social insurance advance", personUserId: ALICE });
await rule({ name: "Health insurance advance", counterpartyIban: IBAN.vzp, outcome: "deduction", incomeSource: "VZP – health insurance advance", personUserId: ALICE });
await rule({ name: "Building savings", counterpartyIban: IBAN.stavebko, outcome: "contribution", assetId: AS.stavebko });
await rule({ name: "Rent", counterpartyIban: IBAN.landlord, outcome: "expense", merchant: "Rent – Korunní 18", categoryId: C.Rent });

// Recurring payments the household has confirmed. Netflix still expects the old price, so it shows as changed.
const recurring = async (merchant, crowns, anchorDate, extra = {}) =>
  api("POST", `${H}/recurring`, { merchantId: M[merchant], expectedAmountMinor: minor(crowns), anchorDate, ...extra });
await recurring("Rent – Korunní 18", 21500, `${START_MONTH}-01`, { categoryId: C.Rent, accountId: A.joint });
await recurring("Netflix", 329, `${START_MONTH}-14`, { categoryId: C.Subscriptions, accountId: A.alice });
await recurring("Spotify", 269, `${START_MONTH}-03`, { categoryId: C.Subscriptions, accountId: A.bob });
await recurring("O2", 699, `${START_MONTH}-20`, { categoryId: C["Internet & phone"], accountId: A.joint });
await recurring("Form Factory", 1190, `${START_MONTH}-01`, { categoryId: C.Sports, accountId: A.bob, paidByUserId: BOB });
await recurring("Adobe", 1490, `${months.find((m) => monthNum(m) === 3) ?? START_MONTH}-04`, { intervalMonths: 12, categoryId: C.Subscriptions, accountId: A.alice, paidByUserId: ALICE });

// What their savings are for: a buffer, a trip with a date and a plan that's a little short, and a far-off one.
const goal = async (name, extra) => api("POST", `${H}/goals?today=${TODAY}`, { name, ...extra });
const yearsOn = (n) => `${Number(TODAY.slice(0, 4)) + n}-06-01`;
await goal("Emergency buffer", { targetMonths: 3, priority: "high", monthlyMinor: minor(5000), allocations: [{ accountId: null, amountMinor: minor(60000) }] });
const japan = await goal("Japan", { targetMinor: minor(120000), targetDate: yearsOn(1), monthlyMinor: minor(3000), allocations: [{ accountId: null, amountMinor: minor(25000) }] });
await goal("New kitchen", { targetMinor: minor(250000), targetDate: yearsOn(5), monthlyMinor: minor(5000), priority: "low" });

// What the trip is made of: flights with an agreed price, the rest planned, and a guidebook bought already.
const line = async (name, planned, extra) => api("POST", `${H}/goals/${japan.id}/lines`, { name, plannedMinor: minor(planned), ...extra });
await line("Flights", 45000, { agreedMinor: minor(42600), dueDate: yearsOn(1).replace("-06-", "-02-") });
await line("Places to stay", 40000, { dueDate: yearsOn(1).replace("-06-", "-05-") });
await line("Food and trains", 30000, { dueDate: yearsOn(1) });
const books = await line("Books and maps", 1500);
const guide = await api("POST", `${H}/expenses`, { date: TODAY, amountMinor: minor(890), merchant: "Luxor", categoryId: null, notes: "Japan guidebook" });
await api("PUT", `${H}/goal-expenses/${guide.id}`, { lineId: books.id });

// What they expect to come and go, for the forecast.
const expect = async (kind, name, crowns, extra) => api("POST", `${H}/planned-items`, { kind, name, amountMinor: minor(crowns), ...extra });
// The next [day] of a month still to come.
const nextOn = (day) => `${Number(TODAY.slice(8)) < day ? TODAY.slice(0, 7) : nextMonth(TODAY.slice(0, 7))}-${day}`;
await expect("income", "Nordwind salary", 59800, { date: nextOn(12), intervalMonths: 1, ownerUserId: BOB });
await expect("income", "Freelance work", 42000, { date: nextOn(20), intervalMonths: 1, ownerUserId: ALICE, notes: "A careful average" });
await expect("expense", "Car service", 9000, { date: `${Number(TODAY.slice(0, 4)) + 1}-03-15`, intervalMonths: 12 });

// Things they'd like to buy.
const want = async (name, crowns, extra) => api("POST", `${H}/wants`, { name, priceMinor: crowns === null ? null : minor(crowns), ...extra });
await want("Robot vacuum", 12990, { shop: "Alza", notes: "With a mop, for the long-haired cat" });
await want("Trail running shoes", 2899, { shop: "Top4Running", ownerUserId: BOB, categoryId: C.Sports });
await want("Cargo bike", 89000, { ownerUserId: ALICE, notes: "Instead of a second car" });
await want("A better desk lamp", null, { ownerUserId: ALICE });
await want("Coffee grinder", 3490, { shop: "Kofio", status: "bought" });

console.log("\nSimulated account balances now (CZK):");
for (const [k, v] of Object.entries(bal)) console.log(`  ${k.padEnd(8)} ${Math.round(v).toLocaleString("en")}`);
console.log(`\nSign in as ${aliceEmail} or ${bobEmail}, password "${PASSWORD}".`);
